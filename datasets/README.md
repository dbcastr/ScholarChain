# ScholarChain datasets

Owner: dataset-engineer. This directory holds the dataset manifest, bounded retrieval scripts, schema notes, license records, small redistributable samples, and the provenance files returned by the subset-v2 acquisition run. It never holds raw corpora. Downloads go to a cache outside the repository.

| Path | Content |
|---|---|
| `dataset-manifest.yaml` | One entry per dataset: source, license (with the URL it was verified from), snapshot, format, sizes, S3 raw prefix pattern, integrity, schema, identifiers, subset rule, linkage fields, update strategy, privacy, limitations, samples, validation. Open and resolved questions are at the end. `conventions.subset_v2` describes the course-run inputs. |
| `schemas/identifiers.yaml` | Identifier formats and check rules (DOI, ORCID, OpenAlex ID, dblp key, OMID, OCI, ROR). |
| `schemas/<dataset>.md` | Schema notes per dataset. `schemas/linkage-keys.md` gives the cross-dataset key crosswalk. |
| `licenses/license-records.md` | Verbatim license evidence with source URLs. |
| `samples/<dataset>/` | Real samples, byte-identical or minimally cleaned, plus files labeled SYNTHETIC. Every sample has a `.provenance.yaml` sidecar. |
| `subsets/templates/` | The shape of every subset-v2 return file (`validate-return --templates` keeps them in step with the validator). |
| `subsets/subset-v2/` | The returned provenance files of the acquisition run (returned 2026-11-23 from the C2.1 run at commit 5c4c1dd). The manifest's course-run facts are copied from these files only, and `scripts/tests/test_acquire.py` checks them against the files. |
| `scripts/` | `fetch-<dataset>.sh`, `subset-dblp.sh`, `filter-subset.sh`, `collect-orcid-ids.sh`, `upload-set.sh`, `make-samples.sh`, `validate-datasets.sh`, `verify-upstream.sh`, `lib/sc_datasets.py`, and `lib/sc_acquire.py`. |

## Portfolio

| Dataset | Course runs | License | Snapshot |
|---|---|---|---|
| dblp | seed: dblp-subset-v2, 10K and 50K inputs | CC0 1.0 | dblp-2026-10-03 |
| OpenAlex | DOI-driven API subset | CC0 1.0 | API retrieval date 2026-11-23 (the 2026-10-14 snapshot is the source of the snapshot-format samples) |
| ORCID Public Data File | iD extract from the 2026 file, e-mail entries redacted | CC0 1.0 | ORCID_2026_10 (2026-10-22). The samples come from ORCID_2025_10. |
| Crossref (REST API by DOI) | DOI-driven API subset | facts, not subject to copyright; abstracts excluded | API retrieval date 2026-11-23 |
| OpenCitations Index | not ingested in course runs | CC0 | figshare v8 (2026-09-08) |

## Commands

```bash
datasets/scripts/validate-datasets.sh            # offline gate: syntax, manifest, samples, self-tests, bounded-by-default, return set
datasets/scripts/validate-datasets.sh --online   # also re-verifies sizes, MD5s, licenses, and snapshot dates upstream (metadata only)
datasets/scripts/make-samples.sh                 # regenerate the real samples (about 3 MB of transfer)
datasets/scripts/make-samples.sh --only er-gold  # opt-in: the 46-work entity-resolution gold-candidate sample under samples/er-gold-v1 (about 3 MB)
datasets/scripts/fetch-dblp.sh --metadata        # every fetch script defaults to --metadata
```

Every sample, metadata, and API transfer is byte-capped whatever the server does: a 200 that ignores Range, a chunked body without Content-Length, or a 206 longer than its Content-Range. The cap is enforced by `curl --max-filesize` plus a `head -c` cutoff that works with any curl version. Range requests must return HTTP 206 with exactly the requested bytes.

Opt-in full downloads over HTTP (dblp, ORCID, OpenCitations) are capped at the published size. They resume with Range, and a transfer stalled below 1 KiB/s for 5 minutes is aborted so that re-running resumes it.

OpenAlex `--full` requests only the objects listed in the snapshot manifest, each by a ranged anonymous `get-object` for at most its missing bytes. Extra objects under the bucket prefix are never requested. That bound is not a client-side cap: the AWS CLI has nothing like `curl --max-filesize`, so it relies on S3 honouring the requested Range. The received Content-Range and byte count are checked after receipt. On a mismatch, that object's partial data is deleted and the run stops. A `head-object` size mismatch stops the run before that object's transfer, and objects already downloaded are kept.

Crossref `--full` uses aria2c, where the torrent metadata fixes the size. `scripts/common.sh` documents the slack. `scripts/tests/test-bounded-transfers.sh` tests the HTTP caps offline against a loopback stub server, and `scripts/tests/test-fetch-scripts.sh` tests the OpenAlex transfer list with a stub `aws`.

Full retrieval is never the default. It requires `--full --confirm-full-download`, prints the expected size first, and exits with status 3 without the confirmation flag. Bulk API subsets (`--bulk-dois`, `--bulk-entities`) require `--confirm-bulk` and exit with status 3 without it. No script uploads to S3. Raw-zone uploads are a manual step of the human with the deployment principal, as in `infra/terraform/README.md` "Raw-zone inputs". A scripted upload would belong to infra-engineer under `scripts/`.

Environment variables (names only; nothing is stored in the repository):

- `SCHOLARCHAIN_DATASET_CACHE`: download cache. The default is `~/.cache/scholarchain/datasets`, and the scripts refuse a cache inside the repository.
- `SCHOLARCHAIN_SUBSET_WORKDIR`: optional subset-v2 workdir. The default is `<cache>/subset-v2`.
- `SCHOLARCHAIN_CONTACT_EMAIL`: optional Crossref polite-pool `mailto`. It is sent only as a query parameter and never written to any output or log.
- `SCHOLARCHAIN_OPENALEX_API_KEY`: optional; sent as a bearer header and never logged.
- `SCHOLARCHAIN_RAW_BUCKET`: the raw-zone bucket that the S3 prefixes in the manifest refer to. Only `upload-set.sh --check --execute` (read-only) reads it.

Requirements: bash 4.4 or newer, curl, head, python3 3.9 or newer with PyYAML, gzip, md5sum, sha256sum, and git. Full OpenAlex retrieval and `upload-set.sh --check --execute` also need the aws CLI v2. Full Crossref retrieval needs aria2c.

## subset-v2 runbook (human, on the laptop under WSL)

Decided on 2026-11-22 in `docs/agent-runs/phase-15/decision-07-10k-50k-orcid.md` and `decision-08-orcid-file-redaction-timeouts.md`. The run produces two nested inputs, subset-v2-10k inside subset-v2-50k, for dblp, Crossref, OpenAlex and ORCID.

- Peak local disk is about 64 GB, mostly the 57.3 GB ORCID archive. About 282 GB is free on C:.
- Expected transfer: dblp 1.1 GB, ORCID 57.3 GB, and about 1-2 GB of API responses.
- Observed in the 2026-11-23 run: the raw-zone upload was 14.41 GB in 77,400 objects, 11.60 GB of it ORCID records at about 150 KB each (about 10x the earlier per-record estimate). The figures are under `conventions.subset_v2.course_run` and `datasets.<id>.course_run` in the manifest.
- Every step is resumable: re-run the same command after an interruption.

**0. Setup.**

```bash
git clone <repository> scholarchain && cd scholarchain && git checkout <approved commit>
git rev-parse HEAD; git status --porcelain            # record the SHA; the status must print nothing
export SCHOLARCHAIN_DATASET_CACHE="$HOME/scholarchain-cache"   # the WSL ext4 disk, NOT /mnt/c
W="$SCHOLARCHAIN_DATASET_CACHE/subset-v2"             # the workdir every step uses
export SCHOLARCHAIN_CONTACT_EMAIL='<your address>'     # optional: Crossref polite pool (3 concurrent, 8/s)
export SCHOLARCHAIN_OPENALEX_API_KEY='<key>'           # optional: enables --batch for OpenAlex works
df -h "$HOME"                                         # also check free space on C: in Windows
python3 -I -B datasets/scripts/lib/sc_acquire.py preflight   # must print "preflight: OK"
```

Every return file records the commit and whether the tree was clean, and `validate-return` refuses a dirty tree. Keep the checkout clean for the whole run: put every file you create (the venue lists, any notes) under `$W`, never in the checkout. An untracked file in the checkout makes the tree dirty. Every generator runs the same preflight before it starts, and refuses a dirty tree or an input file inside the checkout. A mistake therefore stops the step at once instead of surfacing after the long passes. Set the two optional variables only in the shell; they never reach any output.

**1. dblp release and count pass.**

```bash
datasets/scripts/fetch-dblp.sh --full --confirm-full-download   # 1.1 GB; verifies the published MD5
datasets/scripts/subset-dblp.sh --count                          # streaming; writes $W/return/subset-v2/dblp-count.yaml
```

**STOP: venue-list approval (DQ-10; resolved 2026-11-23 in decision-08: 15 and 5 streams, 2010-2026).** Send `$W/return/subset-v2/dblp-count.yaml` and `dblp-stream-summary-top.tsv` to the orchestrator. The human approves two files, one `journals/<x>` or `conf/<x>` stream per line: `venues-v50.txt` (about 50,000 works) and `venues-v10.txt` (about 10,000 works, every line also in V50). Save both under the workdir, as `$W/venues-v50.txt` and `$W/venues-v10.txt`, not in the checkout. The human also approves the year window, by default 2010-2026. `journals/corr` is refused.

**2. Extract both inputs (one pass).**

```bash
datasets/scripts/subset-dblp.sh --extract --v50 "$W/venues-v50.txt" --v10 "$W/venues-v10.txt" [--years 2010-2026]
```

The approved lists are copied into the return set (`venues-v50.txt`, `venues-v10.txt`) by the extract itself.

**3. Crossref and OpenAlex for the 50K DOIs.** These can run in parallel in two terminals and take hours.

```bash
D50="$W/work/dblp-extract/subset-v2-50k.dois.txt"
datasets/scripts/fetch-crossref.sh --bulk-dois "$D50" --confirm-bulk
datasets/scripts/fetch-openalex.sh --bulk-dois "$D50" --confirm-bulk [--batch]   # --batch only with a key
datasets/scripts/fetch-openalex.sh --bulk-entities --confirm-bulk                # after the works
datasets/scripts/filter-subset.sh                                               # deterministic 50K -> 10K copies
```

- If keys still fail after the retries, the assembly stops and lists them. Re-run later to resume. If the failures persist (for example HTTP 400 for a malformed DOI), add `--accept-failures` to record them.
- Abstracts are removed by rule abstract-drop-v1 (DQ-11: the default was kept for the 2026-11-23 run).
- Output is a few JSONL files per entity, each at most 64,000,000 bytes, as Hadoop requires.

**4. ORCID.**

```bash
datasets/scripts/collect-orcid-ids.sh --label subset-v2-50k
datasets/scripts/collect-orcid-ids.sh --label subset-v2-10k                     # checked against the 50K list
python3 -I -B datasets/scripts/lib/sc_acquire.py preflight                      # clean tree before the long download
datasets/scripts/fetch-orcid.sh --full --confirm-full-download                  # 57.3 GB, resumable, MD5 verified
datasets/scripts/fetch-orcid.sh --extract-ids subset-v2-50k --extract-ids subset-v2-10k   # one streaming pass, orcid-redact-v1
```

**Run the long ORCID pass in tmux, with the laptop kept awake.** The extract reads the whole 57 GB archive and takes hours (UNVERIFIED: the 2026-11-23 attempts reached about 44% of the archive in under an hour before memory ran out).

- Plug the laptop in. In Windows, set sleep to "Never" while plugged in, or use PowerToys Awake, for the duration of the pass. The exact Windows setting names are UNVERIFIED.
- Start a tmux session (`sudo apt install tmux` if it is missing): `tmux new -s orcid`. Inside it, repeat the step 0 exports (`SCHOLARCHAIN_DATASET_CACHE`, `W`) and `cd` into the checkout. Then run the extract with a log:

  ```bash
  datasets/scripts/fetch-orcid.sh --extract-ids subset-v2-50k --extract-ids subset-v2-10k 2>&1 | tee "$W/work/orcid-extract.log"
  ```

- Detach with `Ctrl-b d` and reattach with `tmux attach -t orcid`. Keep one WSL terminal window open: tmux survives a closed window, but not a WSL shutdown. Whether WSL stops an idle VM once its last window closes is UNVERIFIED for this WSL version.
- Every million archive members the log prints `peak memory N MiB`. Expect about 200 MiB: 172 MiB was measured on a synthetic archive of 1.6 million members, and the figure does not grow with the archive. The pass stops on its own, with an error and nothing promoted, if its peak passes 2048 MiB (`--max-rss-mib N` changes the limit). To watch the VM's total memory, run `free -m` in a second tmux window (`Ctrl-b c`).
- If the pass stops or the VM dies, re-run the same command. It clears its staging directory and starts the pass again from the beginning.

**Re-running the return set at a new commit.** Every return file records the commit, and `validate-return` refuses a set that mixes commits ("return files come from different commits"). After a script fix, regenerate the whole set from the cache, at the fixed commit, from a clean checkout. No step below sends a network request when the cache is complete:

- the dblp passes read the cached release;
- every Crossref and OpenAlex key already has a cached response (`work/bulk/`);
- the ORCID pass reads the verified archive.

`fetch-dblp.sh --full` and `fetch-orcid.sh --full` write no return file, so they need not be run again. If they are run without `--refresh`, they reuse the cache. dblp re-checks its MD5 locally. ORCID reuses the archive, which its `.sha256` file marks as verified.

```bash
git checkout <fixed commit> && git status --porcelain          # must print nothing
python3 -I -B datasets/scripts/lib/sc_acquire.py preflight      # must print "preflight: OK"
mv "$W/return/subset-v2" "$W/old-return-<previous short SHA>"   # keep the old set out of the new one; outside return/
datasets/scripts/subset-dblp.sh --count
datasets/scripts/subset-dblp.sh --extract --v50 "$W/venues-v50.txt" --v10 "$W/venues-v10.txt"   # same --years as before, if any
D50="$W/work/dblp-extract/subset-v2-50k.dois.txt"
datasets/scripts/fetch-crossref.sh --bulk-dois "$D50" --confirm-bulk
datasets/scripts/fetch-openalex.sh --bulk-dois "$D50" --confirm-bulk
datasets/scripts/fetch-openalex.sh --bulk-entities --confirm-bulk
datasets/scripts/filter-subset.sh
datasets/scripts/collect-orcid-ids.sh --label subset-v2-50k
datasets/scripts/collect-orcid-ids.sh --label subset-v2-10k
datasets/scripts/fetch-orcid.sh --extract-ids subset-v2-50k --extract-ids subset-v2-10k   # in tmux, see above
```

Then continue with steps 5 to 8.

- **Retrieval dates stay truthful.** A bulk job keeps the `snapshot_date` it started with (`work/bulk/<source>/<label>/state.json`): for the 2026-11-23 run, `2026-11-23` for Crossref and OpenAlex. A re-run cannot change it, and passing a different `--snapshot-date` is refused.
- **Each re-run's return file records what that run did.** `retrieval.requests_this_run` is 0. `retrieval.first_request_at_utc` and `last_request_at_utc` span the requests actually sent. `retrieval.request_runs` lists the runs that sent requests, each with its own settings (pool, concurrency, rate, batch).
- **Jobs started before per-run logging (the 2026-11-23 run) are summarised once.** The summary comes from the copy of their last return file under `upload/<dataset>/snapshot_date=<d>/subset-v2-50k/meta/`. So do not delete or move `$W/upload/` or `$W/work/bulk/` before the bulk re-runs. The header `parameters` describe the re-run itself.
- **Leave everything else as it is.** Each step overwrites its own outputs. The extract clears its stale staging directory `$W/work/orcid-extract/staging/` itself. Never delete the cached responses (`$W/work/bulk/`) or the archive.

**5. Upload manifest.**

```bash
datasets/scripts/upload-set.sh --manifest      # meta/SHA256SUMS per prefix and $W/return/subset-v2/raw-zone-upload.yaml
```

**6. Upload (manual, deployment principal; SSE-KMS by bucket default).** `$W/upload/` maps one to one onto the bucket root. `upload-set.sh` never uploads and has no option that would. It only prints the commands:

```bash
datasets/scripts/upload-set.sh --print-upload   # one "aws s3 cp --recursive --dryrun" command per prefix; runs nothing
```

Review the printed commands. Run each one first as printed (with `--dryrun`), then again without `--dryrun`, under the deployment principal. The bucket appears in them only as `${SCHOLARCHAIN_RAW_BUCKET}`. A scripted upload would belong to infra-engineer under `scripts/`. The commands create only keys under these prefixes:

- `dblp/snapshot_date=2026-10-03/subset-v2-{10k,50k}/`
- `crossref/snapshot_date=<retrieval date>/subset-v2-{10k,50k}/`
- `openalex/snapshot_date=<retrieval date>/subset-v2-{10k,50k}/`
- `orcid/snapshot_date=2026-10-22/subset-v2-{10k,50k}/`

It never touches the existing `samples/` objects or the DTD. Run it once. Re-uploading changed files would overwrite raw data, which is a human data decision. The ORCID prefixes hold tens of thousands of small objects, so expect the upload to take some time.

**7. Read-only check.**

```bash
datasets/scripts/upload-set.sh --check                                               # dry run: prints the read-only requests
SCHOLARCHAIN_RAW_BUCKET=<bucket> datasets/scripts/upload-set.sh --check --execute    # list-objects-v2 + head-object only
python3 -I -B datasets/scripts/lib/sc_acquire.py validate-return "$W/return/subset-v2"   # must print OK
```

The check uses the session's credentials. Any principal with read access works, for example the read-only profile.

**8. Return.** Copy `$W/return/subset-v2/` into the repository as `datasets/subsets/subset-v2/`. That is well under 1 MB (the 2026-11-23 set is 326,085 bytes):

- YAML provenance files;
- the top-1500 stream summary;
- the venue lists;
- the gzipped DOI request lists.

It holds no data, no iD lists (only their SHA-256), no absolute paths, no host or user names, no e-mail addresses, no profile, account or bucket name.

Then run `datasets/scripts/validate-datasets.sh`. dataset-engineer records the retrieval dates, observed sizes and SHA-256 values in the manifest (done for the 2026-11-23 set). infra-engineer writes the two configurations from the recommended globs (`hadoop_globs_recommended` in the manifest) and the snapshot dates.

**9. Free the disk.** First `rm "$SCHOLARCHAIN_DATASET_CACHE/orcid/figshare-34697766/ORCID_2026_10_summaries.tar.gz"`. Optionally also delete the dblp release and `$W/work/`, but keep `$W/upload/` until the runs succeed. Deleting files does not shrink the WSL virtual disk. To compact it:

1. In WSL, run `sudo fstrim -av`.
2. In Windows PowerShell, run `wsl.exe --shutdown`.
3. Find the disk path with the registry query in https://learn.microsoft.com/en-us/windows/wsl/disk-space ("How to locate the .vhdx file").
4. In an administrator `diskpart`:

```text
select vdisk file="<path>\ext4.vhdx"
attach vdisk readonly
compact vdisk
detach vdisk
exit
```

`compact vdisk` needs a dynamically expanding VHD that is detached or attached read-only (https://learn.microsoft.com/en-us/windows-server/administration/windows-commands/compact-vdisk). The `fstrim` step and the overall procedure for WSL are UNVERIFIED: the WSL disk-space page documents only expansion. Microsoft advises not to modify the AppData WSL files with other Windows tools, so close WSL first and only use diskpart on the file.
