#!/usr/bin/env bash
# Run the dataset validator self-tests, the offline fetch-script tests, and the offline byte-cap
# tests of the transfer helpers (loopback stub server only). Owner: dataset-engineer.
set -euo pipefail
# Bytecode: every Python call uses -I -B. -I implies -E, so PYTHONDONTWRITEBYTECODE is ignored and
# is deliberately not relied on; test_validators.py also sets sys.dont_write_bytecode.
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
rc=0
python3 -I -B "${HERE}/test_validators.py" || rc=1
"${HERE}/test-fetch-scripts.sh" || rc=1
"${HERE}/test-bounded-transfers.sh" || rc=1
exit "$rc"
