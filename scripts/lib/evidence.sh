# shellcheck shell=bash
# Evidence archive helpers for scripts/archive-evidence.sh. Owner: infra-engineer. Sourced after
# common.sh, never executed; exercised by scripts/tests/test-evidence-lib.sh.
#
# Rules: an archive is built in a private staging directory next to its destination and moved
# into place only when complete, so a destination either does not exist or holds a whole archive;
# an existing destination is never overwritten (exit 26). Every source is resolved by
# sc_ev_source to a physical path that must lie under the documented root of its option inside
# this repository, with no symbolic link in any component below the repository root (exit 92).
# A file is copied only when it is a regular file (not a symbolic link, FIFO or device), its
# repository-relative path is not a state, plan, environment, credential, token or key file, and
# it contains no secret-like text (SC_LEAK_PATTERNS, which fails closed); otherwise the archive is
# refused (exit 92) and nothing is moved into place.

# sc_ev_root: the repository root as a physical path (pwd -P).
sc_ev_root() { (cd -P -- "$SC_REPO_ROOT" 2>/dev/null && pwd -P); }

# sc_ev_forbidden_name <path>: true when the name is a Terraform state, plan or variable file, an
# environment file, a key, keystore or certificate bundle, a credential, token or password file of
# a common tool (docker, gh, git, netrc, npm, pip, postgres, MySQL), or when the path runs through
# a directory that holds credentials (secret/, secrets/, .aws/, .ssh/, .docker/, .gnupg/, .kube/,
# .config/gh/, .terraform.d/, .password-store/).
sc_ev_forbidden_name() {
  local p="$1" b lb
  b="$(basename -- "$p")"
  lb="${b,,}"
  case "$lb" in
    *.tfstate* | *.tfplan* | *.tfvars | *.tfvars.json | .env | .env.* | .envrc | \
      *.pem | *.key | *.p12 | *.pfx | *.jks | *.keystore | *.ppk | *.kdbx | *.gpg | \
      id_rsa* | id_dsa* | id_ecdsa* | id_ed25519* | \
      *credential* | *secret* | *token* | *password* | *passwd* | \
      .netrc | _netrc | .npmrc | .pypirc | .pgpass | .my.cnf | \
      hosts.yml | hosts.yaml)
      # (.git-credentials and .htpasswd are matched by *credential* and *passwd* above.)
      return 0
      ;;
  esac
  case "/${p}/" in
    */secret/* | */secrets/* | */.aws/* | */.ssh/* | */.docker/* | */.gnupg/* | */.kube/* | \
      */.config/gh/* | */.terraform.d/* | */.password-store/*)
      return 0
      ;;
  esac
  return 1
}

# sc_ev_source <path> <d|f> <label> <documented root, for messages> <ERE>
# Resolves one evidence source given on the command line (relative to the caller's physical
# working directory, or absolute) and prints its physical path. Refuses with exit 92 when:
#   - the path has a control character or a '..' component;
#   - the path does not lie inside this repository;
#   - its repository-relative path does not match <ERE> (the option's documented root);
#   - any component below the repository root is a symbolic link (also when written with a
#     trailing slash, which would make a plain [[ -L ]] test follow the link).
# Exit 24 when it does not exist or is not of type <d|f>.
sc_ev_source() {
  local p="$1" type="$2" label="$3" hint="$4" re="$5" root abs rel cur comp
  local -a comps
  [[ -n "$p" ]] || sc_die 2 "${label}: empty path"
  [[ "$p" != *[[:cntrl:]]* ]] || sc_die 92 "${label}: refusing a path with a control character"
  [[ "/${p}/" != */../* ]] || sc_die 92 "${label}: refusing a path with a '..' component: ${p}"
  root="$(sc_ev_root)" || sc_die 24 "the repository root cannot be resolved"
  if [[ "$p" == /* ]]; then abs="$p"; else abs="$(pwd -P)/${p}"; fi
  while [[ "$abs" == *//* ]]; do abs="${abs//\/\//\/}"; done
  while [[ "$abs" == */./* ]]; do abs="${abs//\/.\//\/}"; done
  [[ "$abs" != */. ]] || abs="${abs%/.}"
  while [[ "$abs" == */ && "$abs" != / ]]; do abs="${abs%/}"; done
  if [[ "$abs" == "$root"/* ]]; then
    rel="${abs#"$root"/}"
  elif [[ "$abs" == "$SC_REPO_ROOT"/* ]]; then
    rel="${abs#"$SC_REPO_ROOT"/}"
  else
    sc_die 92 "${label} must be ${hint} inside this repository; refused: ${p}"
  fi
  [[ "$rel" =~ $re ]] || sc_die 92 "${label} must be ${hint}; refused: ${rel}"
  cur="$root"
  IFS=/ read -r -a comps <<<"$rel"
  for comp in "${comps[@]}"; do
    cur="${cur}/${comp}"
    [[ ! -L "$cur" ]] || sc_die 92 "${label}: refusing a symbolic link at ${cur#"$root"/} (sources must be real paths)"
  done
  case "$type" in
    d)
      [[ -d "$cur" ]] || sc_die 24 "${label}: directory not found: ${rel}"
      [[ "$(cd -P -- "$cur" && pwd -P)" == "$cur" ]] || sc_die 92 "${label}: ${rel} does not resolve to itself"
      ;;
    f) [[ -f "$cur" ]] || sc_die 24 "${label}: file not found: ${rel}" ;;
    *) sc_die 2 "internal error: sc_ev_source type ${type}" ;;
  esac
  printf '%s\n' "$cur"
}

# sc_ev_list_release <dir>: NUL-separated, sorted entries directly in <dir> named *.json, *.md,
# *.txt or *.sha256 that are not directories. Symbolic links and other non-regular entries are
# listed on purpose, so sc_ev_copy refuses them (exit 92) instead of skipping them silently.
sc_ev_list_release() {
  find "$1" -mindepth 1 -maxdepth 1 ! -type d \( -name '*.json' -o -name '*.md' -o -name '*.txt' -o -name '*.sha256' \) -print0 |
    LC_ALL=C sort -z
}

# sc_ev_list_tree <dir>: NUL-separated, sorted entries below <dir> that are not directories
# (find does not follow links, so a symbolic link to a directory is listed and then refused).
sc_ev_list_tree() {
  find "$1" -mindepth 1 ! -type d -print0 | LC_ALL=C sort -z
}

# sc_ev_copy <source file> <staging dir> <relative destination name>: copies one checked file.
# Prints the item as compact JSON {source, archivedAs, sha256, bytes}.
sc_ev_copy() {
  local src="$1" stage="$2" rel="$3" dest sum bytes root shown
  root="$(sc_ev_root)" || root="$SC_REPO_ROOT"
  shown="${src#"$root"/}"
  [[ ! -L "$src" ]] || sc_die 92 "refusing a symbolic link: ${shown}"
  [[ -e "$src" ]] || sc_die 24 "evidence source not found: ${shown}"
  [[ -f "$src" ]] || sc_die 92 "refusing a file that is not a regular file: ${shown}"
  if sc_ev_forbidden_name "$shown" || sc_ev_forbidden_name "$rel"; then
    sc_die 92 "refusing a state, plan, credential, token or key file: ${shown}"
  fi
  [[ "$rel" =~ ^[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*$ && "$rel" != *..* ]] ||
    sc_die 2 "internal error: archive name ${rel} is not a plain relative path"
  if sc_leak_scan "$src"; then
    sc_leak_scan_report "$src" | sed 's/^/    secret-like text at /' >&2
    sc_die 92 "refusing ${shown}: it contains secret-like text or could not be scanned (locations above; the text is not printed)"
  fi
  dest="${stage}/${rel}"
  mkdir -p "$(dirname "$dest")"
  [[ ! -e "$dest" ]] || sc_die 2 "two sources map to the same archive name ${rel}"
  cp -- "$src" "$dest"
  chmod 0644 "$dest"
  sum="$(sc_sha256 "$dest")"
  bytes="$(stat -c %s -- "$dest")"
  jq -nc --arg s "$shown" --arg a "$rel" --arg h "$sum" --argjson b "$bytes" \
    '{source:$s, archivedAs:$a, sha256:$h, bytes:$b}'
}

# sc_ev_reference <file>: a file recorded by checksum only (not copied), as compact JSON. A
# symbolic link or another non-regular entry is refused (92); a missing file is 24.
sc_ev_reference() {
  local f="$1" root shown
  root="$(sc_ev_root)" || root="$SC_REPO_ROOT"
  shown="${f#"$root"/}"
  [[ ! -L "$f" ]] || sc_die 92 "refusing a symbolic link among the referenced files: ${shown}"
  [[ -e "$f" ]] || sc_die 24 "referenced file missing: ${shown}"
  [[ -f "$f" ]] || sc_die 92 "refusing a referenced entry that is not a regular file: ${shown}"
  jq -nc --arg p "$shown" --arg h "$(sc_sha256 "$f")" --argjson b "$(stat -c %s -- "$f")" \
    '{path:$p, sha256:$h, bytes:$b}'
}

# sc_ev_checksums <staging dir>: writes SHA256SUMS (sha256sum format, sorted relative paths) over
# every file of the archive except the top-level SHA256SUMS itself. A nested file that is also
# named SHA256SUMS (for example packages/<run>/SHA256SUMS) is covered like any other file
# (Phase 13 repair 02, S1: `! -name SHA256SUMS` used to skip it).
sc_ev_checksums() {
  local stage="$1" sums
  # Computed first, written after: the listing never sees a partial SHA256SUMS.
  sums="$(cd "$stage" && find . -type f ! -path ./SHA256SUMS -print0 | LC_ALL=C sort -z | xargs -0 -r sha256sum | sed 's|  \./|  |')"
  printf '%s\n' "$sums" >"${stage}/SHA256SUMS"
}

# sc_ev_finalize <staging dir> <destination>: moves the complete archive into place; exit 26 when
# the destination exists (archives are never overwritten).
sc_ev_finalize() {
  local stage="$1" dest="$2"
  [[ ! -e "$dest" && ! -L "$dest" ]] || sc_die 26 "the archive destination already exists and is never overwritten: ${dest#"$SC_REPO_ROOT"/}"
  mkdir -p "$(dirname "$dest")"
  mv -T -- "$stage" "$dest"
}
