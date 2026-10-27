# Entity-resolution gold labels: instructions for the human reviewer

Owner of the format: entity-resolution-engineer. Owner of every label: the human reviewer.
No agent writes a file in `gold/labels/`.

## What to label

- Queue: `modules/entity-resolution/review-queue/review-queue-er-gold-v1.jsonl`, one JSON object
  per line (format `er-review-item-v1`). Its run manifest is the `.manifest.json` file next to it.
- Each item is one candidate pair from the Hadoop stage. `a` and `b` are the two author mentions,
  copied verbatim from the source records: name, author position, ORCID and OpenAlex IDs when the
  source asserts them, affiliations, work title, year, venue, DOI, dblp key, and the full author
  list.
- The items are blind. They carry no matcher score, outcome, or rule. Do not look at the matcher's
  outputs while you label.
- The earlier queue `review-queue-samples-v1.jsonl` (86 items, from the small first sample) is kept
  only because earlier evidence references it. Label against `review-queue-er-gold-v1.jsonl`
  (395 items, 357 without a synthetic record). Its `itemHash` values differ from the old queue's.
- Items with `"syntheticSourceRecord": true` come from synthetic sample files. They are excluded
  from gold metrics. You may skip them.

## Decision

For each item, decide whether `a` and `b` are the same real-world researcher.

- `MATCH`: the same person.
- `NON_MATCH`: different people.
- `AMBIGUOUS`: you cannot decide from the evidence you can find. The human architect decides these
  later. They are excluded from metrics until the architect decides.

A matching name is not enough. Use the item's fields, and check outside evidence where you can:
dblp person pages (the dblp homonym number, for example `0001`, is dblp's own disambiguation),
ORCID records, OpenAlex author pages, publisher pages, and homepages. Record what you checked in
`evidence`.

## Label format

Write one JSON object per line (format `er-gold-label-v1`, schema
`gold/gold-label-v1.schema.json`) to a file such as `gold/labels/<your-initials>-<date>.jsonl`:

```json
{"schemaVersion":"er-gold-label-v1","itemId":"cand-...","itemHash":"sha256:...","label":"MATCH","labelSource":"HUMAN","labeler":"<initials>","labeledAt":"2026-10-23","evidence":"same dblp person page; ORCID lists both DOIs"}
```

- Copy `itemId` and `itemHash` from the queue item exactly. The harness drops any label whose
  `itemHash` does not match the item (`ITEM_HASH_MISMATCH`).
- `labelSource` is always `HUMAN`.
- `labeler` is your initials or handle. Never use an email address; the harness rejects it.
- `labeledAt` is an ISO-8601 date or instant.
- `evidence` is free text, or `null`.
- Label each item once. If two labels for one item disagree, both are dropped and the item is
  reported as `DISAGREEING_DUPLICATE_LABELS` for the architect to decide.

## The 200-pair rule

The evaluation harness reports `GOLD` metrics for an entity kind (researcher or work) only when
that kind has at least 200 eligible pairs. Eligible means `labelSource` is `HUMAN`, the label is
`MATCH` or `NON_MATCH`, the item has no synthetic source record, and the item was decided in the
evaluated run. The report's top-level `mode` is only `GOLD` or `NOT_GOLD`; there is no partial mode. It is
`GOLD` only if every entity kind that has items in the review queue has at least 200 eligible
labels. A kind with no queue items at all (WORK today) is reported `NOT_EVALUATED` and neither
makes the top level `GOLD` nor blocks it. Any queue kind below 200, labeled or not, makes the top
level `NOT_GOLD` (reason starting `REFUSED`), and each kind's own `mode` stays visible under
`metrics`. `--require-gold` passes only on `GOLD`. (This is a conservative interpretation awaiting
the architect's confirmation.) Each slice, overall
and per match path, also carries `sufficiency`: `GOLD`, `INSUFFICIENT_FOR_GOLD` (a gold kind's
slice with fewer than 30 pairs), or `NOT_GOLD`. Only quote a figure whose slice says `GOLD`.

The queue is regenerated only with `ReviewQueueCli --samples datasets/samples`; the command
refuses to run without it, refuses any sidecar whose flag line is not exactly `synthetic: true`
or `synthetic: false`, and refuses a root without a sidecar for every source in the candidates
(for example `datasets/samples/openalex`). The queue manifest records the samples root and the
hash of the synthetic record set. A regeneration with any different input, code version, or parameter
changes the queue run ID and so every `itemHash`, so labels must be written against the queue
that is committed when labeling starts.

## Running the evaluation

From the repository root, after an entity-resolution run:

```
sbt "entityResolution/runMain scholarchain.er.evaluation.EvaluationCli --run <er-out>/run=<runId> --queue modules/entity-resolution/review-queue/review-queue-er-gold-v1.jsonl --labels modules/entity-resolution/gold/labels --samples datasets/samples --require-gold true"
```

`--samples` is required. The evaluation recomputes the synthetic record set from the sidecars and
refuses the queue unless its manifest records the same set hash and count, the root covers every
source in the queue, and every item's synthetic flags equal the recomputed ones.

The report lists precision, recall, F1, coverage, unresolved rate, and the confusion matrix for
researcher and work resolution separately, the same metrics per match path, false-positive and
false-negative examples, and a threshold-sensitivity sweep. The sweep is a report only: it never
changes the configured thresholds.

## Which items to label (selection plan)

All 395 items have `selection` = `ALL_CANDIDATES`: the queue holds every candidate, so no item was
chosen by the matcher. The plan below uses only fields that do not depend on any matcher decision
or score (synthetic flag, source, work, `itemId`, which is a hash). Let `Q` be the queue path.

Eligible items (no synthetic record): 357. Of these, 28 are structurally non-obvious (different
work, or both mentions from the same source) and 329 are same-work cross-source pairs.

Plan: label all 28 non-obvious items plus the first 202 same-work cross-source items in `itemId`
order, which is 230 items. Of the 230, 200 are enough for the count rule only if none is
AMBIGUOUS, so the extra 30 are headroom. The first 172 of those 202 are the bare minimum of 200.
The prefix property means you can stop early or extend without redrawing.

```
Q=modules/entity-resolution/review-queue/review-queue-er-gold-v1.jsonl

# the 230 items to label (28 non-obvious + 202 hash-ordered), one per line, sorted by itemId
jq -s -c --argjson n 202 '[.[] | select((.a.syntheticSourceRecord or .b.syntheticSourceRecord) | not)]
  | (map(select(.a.ref.workId != .b.ref.workId or .a.ref.source == .b.ref.source)))
    + (map(select(.a.ref.workId == .b.ref.workId and .a.ref.source != .b.ref.source)) | sort_by(.itemId) | .[:$n])
  | sort_by(.itemId) | .[]' $Q > my-plan.jsonl

# itemId and itemHash to copy into each label
jq -r '[.itemId, .itemHash] | @tsv' my-plan.jsonl

# counts: queue size, eligible, non-obvious, same-work cross-source
jq -s 'length' $Q
jq -s '[.[] | select((.a.syntheticSourceRecord or .b.syntheticSourceRecord) | not)] | length' $Q
jq -s '[.[] | select((.a.syntheticSourceRecord or .b.syntheticSourceRecord) | not)
        | select(.a.ref.workId != .b.ref.workId or .a.ref.source == .b.ref.source)] | length' $Q

# one item, readable
jq 'select(.itemId == "cand-...")' $Q
```

Label all 28 non-obvious items first. They are the only items whose truth is not nearly
guaranteed by shared work and name, and most of the possible NON_MATCH labels sit there. Same-work
pairs share a DOI and an author position; do not skip the check, but expect almost all `MATCH`.
Mention pairs from one work are not independent (one 22-author chapter alone yields 46 queue
items), so treat the count as pairs, not as independent researchers.
Precision is measured on matcher-accepted pairs that are true non-matches. With nearly all labels
`MATCH` there are few such pairs, so expect precision with a wide uncertainty and
`INSUFFICIENT_FOR_GOLD` slices (fewer than 30 pairs). Labeling all 357 eligible items removes the
sampling choice but adds no non-matches.
