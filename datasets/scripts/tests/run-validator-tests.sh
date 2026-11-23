#!/usr/bin/env bash
# Run the dataset validator self-tests, the subset-v2 unit tests, the offline fetch-script tests, the
# offline byte-cap tests of the transfer helpers, and the end-to-end subset-v2 test (loopback stub
# servers and a stub aws only; synthetic fixtures). Owner: dataset-engineer.
set -euo pipefail
# Bytecode: every Python call uses -I -B. -I implies -E, so PYTHONDONTWRITEBYTECODE is ignored and
# is deliberately not relied on; test_validators.py also sets sys.dont_write_bytecode.
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
rc=0
python3 -I -B "${HERE}/test_validators.py" || rc=1
python3 -I -B "${HERE}/test_acquire.py" || rc=1
"${HERE}/test-fetch-scripts.sh" || rc=1
"${HERE}/test-bounded-transfers.sh" || rc=1
"${HERE}/test-subset-v2.sh" || rc=1
exit "$rc"
