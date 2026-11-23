#!/usr/bin/env python3
"""Loopback-only stub of the Crossref and OpenAlex APIs for the subset-v2 tests. Owner: dataset-engineer.

Binds 127.0.0.1 on an ephemeral port, writes the port to --port-file, and answers from a SYNTHETIC
corpus (fixtures_subset_v2.py api-corpus.json). Nothing leaves the host.

Routes:
  /works/<percent-encoded DOI>                Crossref work: 200 {"status":"ok","message":...} or 404
  /works/doi:<DOI>                            OpenAlex work or 404
  /works?filter=doi:https://doi.org/a|...     OpenAlex batch (OR filter); needs an Authorization header
  /authors|institutions|sources|topics/<ID>   OpenAlex entity; a merged author answers 301 to its target
  /authors?filter=openalex:A1|A2              OpenAlex entity batch
A DOI listed under "flaky" answers 429 (Retry-After: 1) the first time it is requested.

Each request appends one JSON line to --log-file: path, query, whether an Authorization header and
a mailto parameter were present, the status, and the number of requests in flight when it started
(so the tests can assert the concurrency bound). Each answer is delayed --delay seconds.
"""

import argparse
import json
import sys
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.dont_write_bytecode = True
PLURAL = {"authors": "A", "institutions": "I", "sources": "S", "topics": "T"}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    corpus: dict = {}
    log_path = ""
    lock = threading.Lock()
    inflight = 0
    flaky_seen: set = set()
    delay = 0.03

    def log_message(self, *args):
        pass

    def send(self, status, obj=None, headers=None):
        body = b"" if obj is None else json.dumps(obj).encode()
        self.send_response(status)
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
        return status

    def route(self, path, query):
        c = self.corpus
        q = urllib.parse.parse_qs(query)
        if path == "/works" and "filter" in q:
            if not self.headers.get("Authorization"):
                return self.send(403, {"error": "key required for the test batch route"})
            flt = q["filter"][0]
            vals = flt.split(":", 1)[1].split("|")
            res = []
            for v in vals:
                d = v[len("https://doi.org/"):] if v.startswith("https://doi.org/") else v
                if d in c["openalex"]:
                    res.append(c["openalex"][d])
            return self.send(200, {"meta": {"count": len(res)}, "results": res})
        if path.startswith("/works/doi:"):
            d = urllib.parse.unquote(path[len("/works/doi:"):])
            return self.send(200, c["openalex"][d]) if d in c["openalex"] else self.send(404, {"error": "not found"})
        if path.startswith("/works/"):
            d = urllib.parse.unquote(path[len("/works/"):])
            if d in c.get("flaky", []) and d not in self.flaky_seen:
                with self.lock:
                    self.flaky_seen.add(d)
                return self.send(429, {"error": "slow down"}, {"Retry-After": "1"})
            if d in c["crossref"]:
                return self.send(200, {"status": "ok", "message-type": "work", "message": c["crossref"][d]},
                                 {"x-rate-limit-limit": "50", "x-rate-limit-interval": "1s"})
            return self.send(404, {"error": "Resource not found."})
        parts = path.strip("/").split("/")
        if parts and parts[0] in PLURAL:
            if len(parts) == 1 and "filter" in q:
                ids = q["filter"][0].split(":", 1)[1].split("|")
                res = [c["entities"][i] for i in ids if c["entities"].get(i)]
                return self.send(200, {"meta": {"count": len(res)}, "results": res})
            if len(parts) == 2:
                i = parts[1]
                if i in c["entities"] and c["entities"][i] is None:
                    return self.send(301, None, {"Location": f"/{parts[0]}/A198"})
                if c["entities"].get(i):
                    return self.send(200, c["entities"][i])
                return self.send(404, {"error": "not found"})
        return self.send(404, {"error": "no route"})

    def do_GET(self):
        with self.lock:
            Handler.inflight += 1
            inflight = Handler.inflight
        try:
            time.sleep(self.delay)
            u = urllib.parse.urlsplit(self.path)
            status = self.route(u.path, u.query)
        finally:
            with self.lock:
                Handler.inflight -= 1
        with self.lock:
            with open(self.log_path, "a", encoding="utf-8") as fh:
                fh.write(json.dumps({"path": u.path, "query": u.query, "auth": bool(self.headers.get("Authorization")),
                                     "mailto": "mailto=" in u.query, "status": status, "inflight": inflight}) + "\n")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port-file", required=True)
    ap.add_argument("--log-file", required=True)
    ap.add_argument("--corpus", required=True)
    ap.add_argument("--delay", type=float, default=0.03)
    a = ap.parse_args()
    Handler.corpus = json.load(open(a.corpus, encoding="utf-8"))
    Handler.log_path = a.log_file
    Handler.delay = a.delay
    srv = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    srv.daemon_threads = True
    with open(a.port_file + ".tmp", "w") as fh:
        fh.write(str(srv.server_address[1]))
    import os

    os.replace(a.port_file + ".tmp", a.port_file)
    srv.serve_forever()


if __name__ == "__main__":
    main()
