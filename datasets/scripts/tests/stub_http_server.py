#!/usr/bin/env python3
"""Loopback-only HTTP stub for the offline transfer-cap tests. Owner: dataset-engineer.

Binds 127.0.0.1 on an ephemeral port, writes the port to --port-file, and serves synthetic bytes
(byte i of every resource is i % 256). Nothing is read from disk and nothing leaves the host.

Request path: /<mode>/<size>/<name>. <size> is the resource size in bytes. Modes:
  range-ok          honors "Range: bytes=a-b" and "bytes=a-" with 206 + Content-Range; 200 without Range
  ignore-cl         ignores Range; 200 with Content-Length <size> and the whole body
  ignore-chunked    ignores Range; 200, chunked, no Content-Length, streams <size> bytes
  ignore-close      ignores Range; 200, no Content-Length, body delimited by connection close
  lying-206         answers 206 with a Content-Range for the requested window, but streams <size>
                    bytes chunked (a broken proxy)

Every finished request appends one JSON line to --log-file: mode, range header, status, and
"sent", the body bytes the kernel accepted before the client went away. The send buffer is pinned
small so "sent" stays close to what the client actually consumed.
"""

import argparse
import json
import os
import re
import socket
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.dont_write_bytecode = True

BLOCK = 65536
PATTERN = bytes(range(256)) * (BLOCK // 256 + 1)
SNDBUF = 65536


def chunk(offset: int, n: int) -> bytes:
    start = offset % 256
    return PATTERN[start:start + n]


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    log_path = ""
    lock = threading.Lock()

    def log_message(self, *args):  # silence default stderr logging
        pass

    def setup(self):
        self.request.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, SNDBUF)
        super().setup()

    def handle(self):
        try:
            super().handle()
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            pass  # the client hung up on purpose (that is what the tests provoke)

    def record(self, entry):
        with self.lock, open(self.log_path, "a", encoding="utf-8") as f:
            f.write(json.dumps(entry, sort_keys=True) + "\n")

    def stream(self, offset, length, chunked):
        """Write <length> body bytes starting at resource offset <offset>; returns bytes accepted."""
        sent = 0
        try:
            while sent < length:
                n = min(BLOCK, length - sent)
                data = chunk(offset + sent, n)
                if chunked:
                    self.wfile.write(b"%x\r\n" % n + data + b"\r\n")
                else:
                    self.wfile.write(data)
                sent += n
            if chunked:
                self.wfile.write(b"0\r\n\r\n")
        except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
            self.close_connection = True
        return sent

    def do_GET(self):
        m = re.fullmatch(r"/([a-z0-9-]+)/([0-9]+)/[^/]*", self.path)
        if not m:
            self.send_error(404)
            return
        mode, size = m.group(1), int(m.group(2))
        rng = self.headers.get("Range", "")
        status, sent = 200, 0
        if mode == "range-ok":
            r = re.fullmatch(r"bytes=([0-9]+)-([0-9]*)", rng)
            if r:
                a = int(r.group(1))
                b = min(int(r.group(2)) if r.group(2) else size - 1, size - 1)
                if a >= size:
                    status = 416
                    self.send_response(416)
                    self.send_header("Content-Range", "bytes */%d" % size)
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                else:
                    status = 206
                    self.send_response(206)
                    self.send_header("Content-Range", "bytes %d-%d/%d" % (a, b, size))
                    self.send_header("Content-Length", str(b - a + 1))
                    self.end_headers()
                    sent = self.stream(a, b - a + 1, chunked=False)
            else:
                self.send_response(200)
                self.send_header("Content-Length", str(size))
                self.end_headers()
                sent = self.stream(0, size, chunked=False)
        elif mode == "ignore-cl":
            self.send_response(200)
            self.send_header("Content-Length", str(size))
            self.end_headers()
            sent = self.stream(0, size, chunked=False)
        elif mode == "ignore-chunked":
            self.send_response(200)
            self.send_header("Transfer-Encoding", "chunked")
            self.end_headers()
            sent = self.stream(0, size, chunked=True)
        elif mode == "ignore-close":
            self.send_response(200)
            self.send_header("Connection", "close")
            self.end_headers()
            self.close_connection = True
            sent = self.stream(0, size, chunked=False)
        elif mode == "lying-206":
            r = re.fullmatch(r"bytes=([0-9]+)-([0-9]*)", rng)
            a = int(r.group(1)) if r else 0
            b = int(r.group(2)) if r and r.group(2) else size - 1
            status = 206
            self.send_response(206)
            self.send_header("Content-Range", "bytes %d-%d/%d" % (a, b, size))
            self.send_header("Transfer-Encoding", "chunked")
            self.end_headers()
            sent = self.stream(a, size, chunked=True)
        else:
            self.send_error(404)
            return
        self.record({"mode": mode, "range": rng, "status": status, "sent": sent})


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port-file", required=True)
    ap.add_argument("--log-file", required=True)
    args = ap.parse_args()
    Handler.log_path = args.log_file
    open(args.log_file, "w").close()
    srv = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    srv.daemon_threads = True
    with open(args.port_file + ".tmp", "w") as f:
        f.write(str(srv.server_address[1]))
    os.replace(args.port_file + ".tmp", args.port_file)
    srv.serve_forever()


if __name__ == "__main__":
    main()
