#!/usr/bin/env bash
# Offline checks of the course input files (Phase 15 work order 13; decisions 07 and 08;
# infra/terraform/README.md "Course inputs"). Owner: infra-engineer. Reads files only, plus Python
# (python3 -I -B scripts/tests/lib/config-inputs.py, read-only) on the repository files and on
# mutated copies in a temporary directory. No AWS call, no network, no repository path written.
#
#   C1 the two dblp-subset-v2 input files differ only in the input name: replacing 10k with 50k
#      (and 10K with 50K) in the 10k file gives the 50k file byte for byte.
#   C2 the deployed file infra/config/scholarchain-config-course.yaml is a byte-identical copy of
#      infra/config/inputs/scholarchain-config-course-<pipeline_input>.yaml, where pipeline_input
#      is the value in infra/terraform/environments/course.tfvars (the rule config.tf enforces at
#      plan time, checked here without Terraform).
#   C3 scripts/tests/lib/config-inputs.py passes on the three input files and the dataset manifest:
#      the dblp-subset-v2 inputs differ from the samples input only in hadoop.snapshots,
#      hadoop.inputs, hadoop.partitions and storageRuntime.load.maxRecords; the snapshots, the
#      placeholder, the manifest's recommended globs, partitions 6/3/6/6/6, maxRecords 1000000,
#      maxConnections >= 8, equal Spark partitions and equal retrieval dates on both inputs.
#   C4 the input files are complete scholarchain-config-v1 documents with the placeholder only
#      where a retrieval date belongs (filled in since work order 17: no placeholder left).
#   C5 scripts/tests/lib/config-upload.py passes on the two dblp-subset-v2 inputs and the return
#      set datasets/subsets/subset-v2/ (Phase 15 work order 17): the snapshot dates are the
#      return set's (openalex and crossref 2026-11-23, the retrieval date; dblp 2026-10-03; orcid
#      2026-10-22), and every glob names an uploaded prefix (raw-zone-upload.yaml) and matches
#      uploaded data objects, never meta/ (the ORCID glob against the ORCID extract's layout).
#   M  mutated copies, each must be reported by config-inputs.py: a changed value outside the
#      allowed sections, a samples glob in an input, the opencitations snapshot re-added, a glob
#      that is not the manifest's, the placeholder in another key, different retrieval dates on
#      the two inputs, partitions 4/2/4/2/4; the placeholder put back on both inputs is accepted
#      by config-inputs.py (a structural check) and reported by config-upload.py; and, reported by
#      config-upload.py: a retrieval date that is not the return set's on both inputs, a glob of a
#      prefix that was not uploaded, and a glob that matches only meta/ objects.
set -euo pipefail
IFS=$'\n\t'
# shellcheck source=scripts/tests/lib/harness.sh
source "$(dirname "${BASH_SOURCE[0]}")/lib/harness.sh"
sc_t_isolate
sc_t_tmp

R="$SC_T_REPO"
IN="${R}/infra/config/inputs"
S="${IN}/scholarchain-config-course-samples.yaml"
K10="${IN}/scholarchain-config-course-10k.yaml"
K50="${IN}/scholarchain-config-course-50k.yaml"
DEPLOYED="${R}/infra/config/scholarchain-config-course.yaml"
TFVARS="${R}/infra/terraform/environments/course.tfvars"
MANIFEST="${R}/datasets/dataset-manifest.yaml"
CHECKER="${SC_T_DIR}/lib/config-inputs.py"
PH="RETRIEVAL-DATE-UNSET"

RETURN_SET="${R}/datasets/subsets/subset-v2"
UPLOAD_CHECKER="${SC_T_DIR}/lib/config-upload.py"

check() { python3 -I -B "$CHECKER" "$1" "$2" "$3" "$MANIFEST"; }
check_upload() { python3 -I -B "$UPLOAD_CHECKER" "$1" "$2" "$RETURN_SET"; }

echo "== C1: the two dblp-subset-v2 inputs differ only in the input name"
sc_t_eq "replacing 10k with 50k in the 10k file gives the 50k file exactly" "" \
  "$(diff <(sed 's/10k/50k/g; s/10K/50K/g' "$K10") "$K50" || true)"
sc_t_eq "the 10k file names no 50k input" 0 "$(grep -cE '(^|[^0-9])50[kK]' "$K10" || true)"

echo "== C2: the deployed file is the input that course.tfvars names"
input="$(sed -n 's/^pipeline_input[[:space:]]*=[[:space:]]*"\([a-z0-9]*\)"[[:space:]]*$/\1/p' "$TFVARS")"
sc_t_eq "course.tfvars sets pipeline_input once to samples, 10k or 50k" yes \
  "$([[ "$(grep -c '^pipeline_input[[:space:]]*=' "$TFVARS")" == 1 && "$input" =~ ^(samples|10k|50k)$ ]] && echo yes || echo no)"
if [[ -n "$input" ]] && cmp -s "$DEPLOYED" "${IN}/scholarchain-config-course-${input}.yaml"; then
  sc_t_pass "the deployed file is byte-identical to inputs/scholarchain-config-course-${input}.yaml"
else
  sc_t_fail "the deployed file is byte-identical to inputs/scholarchain-config-course-${input:-?}.yaml"
fi

echo "== C3: structure against the samples input and the dataset manifest"
if out="$(check "$S" "$K10" "$K50" 2>&1)"; then
  sc_t_pass "config-inputs.py passes ($(grep -c '^CHECKED ' <<<"$out") rules)"
else
  sc_t_fail "config-inputs.py reports violations"
  printf '%s\n' "$out"
fi

echo "== C4: complete documents, placeholder only where a retrieval date belongs"
for f in "$S" "$K10" "$K50"; do
  sc_t_grep "${f##*/} is a scholarchain-config-v1 document" '^configVersion: "scholarchain-config-v1"$' "$f"
done
sc_t_eq "the samples input holds no placeholder outside comments" 0 "$(grep -v '^[[:space:]]*#' "$S" | grep -c "$PH" || true)"
for f in "$K10" "$K50"; do
  n="$(grep -v '^[[:space:]]*#' "$f" | grep -c "$PH" || true)"
  if [[ "$n" == 0 ]]; then
    sc_t_pass "${f##*/}: the retrieval dates are filled in"
  else
    sc_t_eq "${f##*/}: the placeholder is the openalex and crossref snapshot value (2 lines)" 2 "$n"
  fi
done

echo "== C5: dates and globs against the uploaded raw zone (return set)"
if out="$(check_upload "$K10" "$K50" 2>&1)"; then
  sc_t_pass "config-upload.py passes ($(grep -c '^CHECKED ' <<<"$out") rules)"
  sc_t_eq "config-upload.py checked 8 globs per input" 16 "$(grep -cE '^CHECKED (10k|50k): [A-Za-z]+ glob ' <<<"$out" || true)"
else
  sc_t_fail "config-upload.py reports violations"
  printf '%s\n' "$out"
fi

echo "== M: mutated copies must be reported"
M="${SC_T_TMP}/m"
mkdir -p "$M"
# mut <name> <description> <file to mutate: 10k|50k> <sed script> <expected VIOLATION fragment>
mut() {
  local name="$1" desc="$2" which="$3" script="$4" frag="$5" a="$K10" b="$K50" out rc=0
  cp -- "$K10" "${M}/${name}-10k.yaml"
  cp -- "$K50" "${M}/${name}-50k.yaml"
  sed -i "$script" "${M}/${name}-${which}.yaml"
  a="${M}/${name}-10k.yaml"
  b="${M}/${name}-50k.yaml"
  if cmp -s "${M}/${name}-${which}.yaml" "$([[ "$which" == 10k ]] && echo "$K10" || echo "$K50")"; then
    sc_t_fail "${name} not applied (${desc}; update this test)"
    return 0
  fi
  out="$(check "$S" "$a" "$b" 2>&1)" || rc=$?
  if [[ "$rc" -eq 1 ]] && grep -F -- "$frag" <<<"$out" | grep -q '^VIOLATION '; then
    sc_t_pass "${name} ${desc} is reported"
  else
    sc_t_fail "${name} ${desc} is reported (exit ${rc})"
    printf '%s\n' "$out"
  fi
}
mut m1 "a changed value outside the allowed sections (retrieval.graphLimit)" 50k \
  's/^  graphLimit: 100$/  graphLimit: 99/' 'retrieval.graphLimit'
mut m2 "a samples glob in an input" 10k \
  's#^    crossrefWorks: \["subset-v2-10k/works/\*\.jsonl"\]$#    crossrefWorks: ["samples/*.jsonl"]#' 'hadoop.inputs.crossrefWorks'
mut m3 "the opencitations snapshot re-added" 10k \
  's/^    crossref: \("[^"]*"\)$/    crossref: \1\n    opencitations: "2026-09-08"/' 'hadoop.snapshots'
mut m4 "a glob that is not the manifest's (works/ without the entity directory)" 50k \
  's#^    openalexWorks: \["subset-v2-50k/works/\*\.jsonl"\]$#    openalexWorks: ["subset-v2-50k/*.jsonl"]#' 'hadoop.inputs.openalexWorks'
mut m5 "the placeholder in another key" 10k \
  "s/^    dblp: \"2026-10-03\"\$/    dblp: \"${PH}\"/" 'hadoop.snapshots'
mut m6 "different retrieval dates on the two inputs" 50k \
  's/^    openalex: "[^"]*"$/    openalex: "2026-11-30"/' 'hadoop.snapshots.openalex differs'
mut m7 "partitions 4/2/4/2/4 (the samples values)" 10k \
  's/^    normalize: 6$/    normalize: 4/' 'hadoop.partitions'
# umut <name> <description> <sed -E script applied to both inputs> <expected VIOLATION fragment>:
# config-upload.py must report the mutated pair.
umut() {
  local name="$1" desc="$2" script="$3" frag="$4" out rc=0
  cp -- "$K10" "${M}/${name}-10k.yaml"
  cp -- "$K50" "${M}/${name}-50k.yaml"
  sed -i -E "$script" "${M}/${name}-10k.yaml" "${M}/${name}-50k.yaml"
  if cmp -s "${M}/${name}-10k.yaml" "$K10" || cmp -s "${M}/${name}-50k.yaml" "$K50"; then
    sc_t_fail "${name} not applied (${desc}; update this test)"
    return 0
  fi
  out="$(check_upload "${M}/${name}-10k.yaml" "${M}/${name}-50k.yaml" 2>&1)" || rc=$?
  if [[ "$rc" -eq 1 ]] && grep -F -- "$frag" <<<"$out" | grep -q '^VIOLATION '; then
    sc_t_pass "${name} ${desc} is reported by config-upload.py"
  else
    sc_t_fail "${name} ${desc} is reported by config-upload.py (exit ${rc})"
    printf '%s\n' "$out"
  fi
}
UNFILL="s/^    (openalex|crossref): \"[0-9]{4}-[0-9]{2}-[0-9]{2}\"\$/    \\1: \"${PH}\"/"
cp -- "$K10" "${M}/unfilled-10k.yaml"
cp -- "$K50" "${M}/unfilled-50k.yaml"
sed -i -E "$UNFILL" "${M}/unfilled-10k.yaml" "${M}/unfilled-50k.yaml"
out=""
if [[ "$(grep -v '^[[:space:]]*#' "${M}/unfilled-10k.yaml" | grep -c "$PH" || true)" == 2 ]] &&
  out="$(check "$S" "${M}/unfilled-10k.yaml" "${M}/unfilled-50k.yaml" 2>&1)"; then
  sc_t_pass "the placeholder put back on both inputs is structurally accepted by config-inputs.py"
else
  sc_t_fail "the placeholder put back on both inputs is structurally accepted by config-inputs.py"
  printf '%s\n' "$out"
fi
umut u1 "the placeholder put back on both inputs" "$UNFILL" 'hadoop.snapshots.openalex'
umut u2 "a retrieval date that is not the return set's (both inputs)" \
  's/^    crossref: "[^"]*"$/    crossref: "2026-11-25"/' 'hadoop.snapshots.crossref'
umut u3 "a glob of a prefix that was not uploaded" \
  's#^    openalexTopics: \["subset-v2-(10k|50k)/topics/\*\.jsonl"\]$#    openalexTopics: ["subset-v3-\1/topics/*.jsonl"]#' 'was not uploaded'
umut u4 "a glob that matches only meta/ objects" \
  's#^    crossrefWorks: \["subset-v2-(10k|50k)/works/\*\.jsonl"\]$#    crossrefWorks: ["subset-v2-\1/meta/*"]#' 'matches meta/ objects'

sc_t_done "test-config-course-inputs"
