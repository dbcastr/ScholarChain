# shellcheck shell=bash
# Static AWS CLI call scanner for the offline self-tests. Owner: infra-engineer. Sourced, never
# executed; reads files only.
#
# sc_t_aws_service_ops <service-regex> <file>...: prints "<service> <operation>" for every AWS CLI
# call in the files whose service matches the extended regex (anchored), for example
# 'route53|route53domains|acm'. A call is a word that, after quotes and backslashes are removed
# from it, ends in `aws` or `sc_aws` after its last character outside [A-Za-z0-9_] (so `$(sc_aws`,
# `json="$(sc_aws`, `/usr/bin/aws`, `timeout 60 aws`, `X=1 sc_aws`, and the quoted or escaped
# command words `"aws"`, `'sc_aws'` and `\aws` all count; review-report-03 finding 2),
# followed by any global options (`--no-cli-pager`; `--region`, `--profile`, `--output`, ... with
# their value) and the service word (quotes and backslashes removed). Backslash-continued lines
# are joined first, so an operation
# on the next line is still seen. An operation that is not a plain [a-z0-9-] word (a variable, a
# quoted word, or nothing because the line ends) prints as "?", so it never passes as a read.
# Comment lines are scanned too (fail closed: a comment that shows a write call is flagged).
# A service word that is not a plain [a-z0-9-] word after quote and backslash removal (a variable
# such as `sc_aws "$svc" op`, a command substitution, an empty word) prints as "? ?" whatever the
# service regex, so a dynamic call never passes silently (review-report-32 finding 4). The one
# exception is the forwarder that defines the wrapper itself: a line that starts with
# `sc_aws() {` and whose service word is exactly `"$@"`. Its calls are the literal sc_aws call
# sites, which are scanned in their own right.
# Residual (not closed; covered by code review): a call whose command word is not a literal `aws`
# or `sc_aws` in the scanned text is not seen at all, for example a command word held in a
# variable (`c=aws; $c ...`), eval, or a function defined outside the scanned files that forwards
# its arguments to the CLI (inside the scanned files such a forwarder prints "? ?").
sc_t_aws_service_ops() {
  local services="$1"
  shift
  awk -v svc="^(${services})$" '
    function scan(line,   n, w, i, j, word, s, op) {
      n = split(line, w, /[ \t]+/)
      for (i = 1; i <= n; i++) {
        word = w[i]
        gsub(/["\047\\]/, "", word)
        sub(/^.*[^A-Za-z0-9_]/, "", word)
        if (word != "aws" && word != "sc_aws") continue
        j = i + 1
        while (j <= n && w[j] ~ /^-/) {
          if (w[j] ~ /^--(region|profile|output|endpoint-url|query|color|ca-bundle|cli-read-timeout|cli-connect-timeout|cli-binary-format)$/) j++
          j++
        }
        if (j > n) continue
        s = w[j]
        gsub(/["\047\\]/, "", s)
        if (s !~ /^[a-z0-9][a-z0-9-]*$/) {
          if (line ~ /^sc_aws\(\) [{]/ && w[j] ~ /^"[$]@";?$/) continue
          print "?", "?"
          continue
        }
        if (s !~ svc) continue
        op = (j + 1 <= n) ? w[j + 1] : ""
        if (op !~ /^[a-z0-9-]+$/) op = "?"
        print s, op
      }
    }
    {
      line = $0
      while (line ~ /\\[ \t]*$/) {
        sub(/\\[ \t]*$/, " ", line)
        if ((getline nxt) <= 0) break
        line = line nxt
      }
      scan(line)
    }' "$@"
}

# sc_t_aws_ops_read_only <service-regex> <file>...: prints the distinct "<service> <operation>"
# pairs (one per line) and succeeds only when there is at least one and every operation matches
# ^(list|get|describe)-.
sc_t_aws_ops_read_only() {
  local ops
  ops="$(sc_t_aws_service_ops "$@" | LC_ALL=C sort -u)"
  printf '%s\n' "$ops"
  [[ -n "$ops" ]] || return 1
  ! awk '$2 !~ /^(list|get|describe)-/ { bad = 1 } END { exit !bad }' <<<"$ops"
}
