#!/usr/bin/env python3
"""Self-tests for the dataset validators and samplers. Owner: dataset-engineer.

Run through datasets/scripts/tests/run-validator-tests.sh, which loads the library from
datasets/scripts/lib by absolute path. No network access.

Every negative case mutates a known-good input in one way and asserts that the specific
error message appears. If a check is removed or weakened, its test fails.
"""

from __future__ import annotations

import copy
import gzip
import importlib.util
import io
import shutil
import sys
import tarfile
import tempfile
import traceback
from pathlib import Path

# exec_module would otherwise write datasets/scripts/lib/__pycache__/*.pyc. -I implies -E, so
# PYTHONDONTWRITEBYTECODE is ignored; set the flag explicitly (and the runner also passes -B).
sys.dont_write_bytecode = True

LIB = Path(__file__).resolve().parent.parent / "lib" / "sc_datasets.py"
spec = importlib.util.spec_from_file_location("sc_datasets", LIB)
sc = importlib.util.module_from_spec(spec)
assert spec.loader is not None
spec.loader.exec_module(sc)

import yaml  # noqa: E402  (PyYAML is required by the library as well)

MANIFEST = sc.DATASETS_DIR / "dataset-manifest.yaml"
RESULTS: list[tuple[str, bool, str]] = []


def case(fn):
    try:
        fn()
        RESULTS.append((fn.__name__, True, ""))
    except AssertionError as e:
        RESULTS.append((fn.__name__, False, str(e) or traceback.format_exc(limit=1)))
    except Exception:  # pragma: no cover
        RESULTS.append((fn.__name__, False, traceback.format_exc(limit=2)))
    return fn


def base_manifest() -> dict:
    return yaml.safe_load(MANIFEST.read_text(encoding="utf-8"))


def manifest_errors(mutate) -> list[str]:
    m = copy.deepcopy(base_manifest())
    mutate(m)
    with tempfile.TemporaryDirectory() as td:
        p = Path(td) / "manifest.yaml"
        p.write_text(yaml.safe_dump(m, sort_keys=False, allow_unicode=True), encoding="utf-8")
        return sc.validate_manifest(p)


def expect_error(mutate, needle: str):
    errs = manifest_errors(mutate)
    assert any(needle in e for e in errs), f"expected an error containing {needle!r}, got {errs}"


# --- manifest: positive -------------------------------------------------------------------

@case
def real_manifest_passes():
    errs = sc.validate_manifest(MANIFEST)
    assert errs == [], errs


@case
def real_manifest_has_dblp_plus_three_required_enrichments():
    m = base_manifest()["datasets"]
    req = sorted(k for k, v in m.items() if k != "dblp" and v["required"])
    assert req == ["crossref", "openalex", "orcid"], req


# --- manifest: negative -------------------------------------------------------------------

@case
def rejects_missing_license():
    expect_error(lambda m: m["datasets"]["orcid"].pop("license"), "datasets.orcid.license.name")


@case
def rejects_hardcoded_bucket():
    def mut(m):
        m["datasets"]["dblp"]["storage"]["raw_prefix"] = "s3://scholarchain-raw-prod/dblp/snapshot_date=2026-10-03/"
    expect_error(mut, "hardcoded S3 bucket")


@case
def rejects_fake_looking_sha256():
    def mut(m):
        m["datasets"]["dblp"]["integrity"]["sha256"] = "0123abcd"
    expect_error(mut, "integrity.sha256 must be")


@case
def rejects_fewer_than_three_required_enrichments():
    def mut(m):
        m["datasets"]["crossref"]["required"] = False
    expect_error(mut, "at least three required enrichment datasets")


@case
def rejects_free_text_snapshot_date():
    def mut(m):
        m["datasets"]["openalex"]["snapshot"]["snapshot_date"] = "October 2026"
    expect_error(mut, "snapshot.snapshot_date must be")


@case
def rejects_contact_address_in_manifest():
    def mut(m):
        m["datasets"]["crossref"]["limitations"].append("contact someone.person@university.edu")
    expect_error(mut, "possible secret or personal contact")


@case
def rejects_key_required_without_env_var_name():
    def mut(m):
        m["datasets"]["opencitations"]["retrieval"]["api_key_required"] = True
    expect_error(mut, "api_key_env_var required")


@case
def rejects_unverified_license_source_without_marker():
    def mut(m):
        m["datasets"]["openalex"]["license"]["verified_from"] = "openalex.org"
    expect_error(mut, "verified_from must be")


@case
def rejects_unknown_identifier_kind():
    def mut(m):
        m["datasets"]["dblp"]["identifiers"][0]["kind"] = "isbn"
    expect_error(mut, "identifiers[0].kind")


@case
def rejects_missing_validation_commands():
    expect_error(lambda m: m["datasets"]["crossref"].pop("validation"), "datasets.crossref.validation")


@case
def rejects_missing_owning_agent():
    expect_error(lambda m: m["datasets"]["openalex"].pop("owning_agent"), "datasets.openalex.owning_agent")


@case
def rejects_numeric_size_without_source():
    def mut(m):
        m["datasets"]["dblp"]["size"]["expected"].pop("source")
    expect_error(mut, "size.expected.source is required")


@case
def rejects_missing_sample_file():
    def mut(m):
        m["datasets"]["dblp"]["samples"][0]["path"] = "datasets/samples/dblp/does-not-exist.xml"
    expect_error(mut, "file not found: datasets/samples/dblp/does-not-exist.xml")


@case
def every_required_field_label_is_enforced():
    # Removing any one required path must produce an error naming that path.
    for label, path in sc.REQUIRED_DATASET_FIELDS.items():
        parts = path.split(".")

        def mut(m, parts=parts):
            cur = m["datasets"]["dblp"]
            for p in parts[:-1]:
                cur = cur[p]
            cur.pop(parts[-1])

        errs = manifest_errors(mut)
        assert any(f"datasets.dblp.{path}" in e for e in errs), f"{label}: no error for removing {path}: {errs}"


# --- dblp DTD pin (review finding 1) ------------------------------------------------------

@case
def real_manifest_pins_the_dtd_named_by_the_release_doctype():
    d = base_manifest()["datasets"]["dblp"]
    real = (sc.DATASETS_DIR / "samples/dblp/dblp-2026-10-03-head-sample.xml").read_bytes().decode("latin-1")
    sid = sc.dblp_doctype_system_id(real)
    assert sid == "dblp-2023-06-28.dtd", sid
    assert d["schema"]["dtd"]["system_id"] == sid
    assert d["schema"]["schema_version"] == "dblp-dtd-2023-06-28"
    assert sid in d["storage"]["objects"] and "dblp.dtd" not in d["storage"]["objects"]


@case
def rejects_rolling_dtd_object_name():
    def mut(m):
        objs = m["datasets"]["dblp"]["storage"]["objects"]
        objs[objs.index("dblp-2023-06-28.dtd")] = "dblp.dtd"
    errs = manifest_errors(mut)
    assert any("must store the DTD under its DOCTYPE system ID dblp-2023-06-28.dtd" in e for e in errs), errs
    assert any("must not store the rolling dblp.dtd" in e for e in errs), errs


@case
def rejects_schema_version_not_derived_from_dtd():
    def mut(m):
        m["datasets"]["dblp"]["schema"]["schema_version"] = "dblp-dtd-2023-05-10"
    expect_error(mut, "schema.schema_version must be dblp-dtd-2023-06-28")


@case
def rejects_missing_dtd_pin():
    expect_error(lambda m: m["datasets"]["dblp"]["schema"].pop("dtd"), "datasets.dblp.schema.dtd: missing pinned DTD")


@case
def rejects_bad_dtd_hashes_and_url():
    def mut(m):
        dtd = m["datasets"]["dblp"]["schema"]["dtd"]
        dtd["sha256"] = "TBD"
        dtd["source_url"] = "https://dblp.org/xml/dblp.dtd"
    errs = manifest_errors(mut)
    assert any("schema.dtd.sha256 must be 64" in e for e in errs), errs
    assert any("source_url must be an https URL ending in /dblp-2023-06-28.dtd" in e for e in errs), errs


@case
def rejects_dtd_md5_differing_from_published():
    def mut(m):
        m["datasets"]["dblp"]["schema"]["dtd"]["md5"] = "0" * 32
    expect_error(mut, "md5 of dblp-2023-06-28.dtd differs from schema.dtd.md5")


# --- identifiers -------------------------------------------------------------------------

@case
def orcid_checksum_rules():
    assert sc.orcid_valid("0000-0002-9834-9600")
    assert sc.orcid_valid("https://orcid.org/0000-0003-2439-350X")
    assert not sc.orcid_valid("0000-0002-9834-9601"), "wrong check digit accepted"
    assert not sc.orcid_valid("0000-0003-2439-350x"), "lowercase x accepted"
    assert not sc.orcid_valid("0000000298349600"), "unhyphenated form accepted"
    assert sc.orcid_check_digit("000000000000001") == "X"


@case
def doi_normalization_rules():
    assert sc.doi_normalize("https://doi.org/10.5555/SCHOLARCHAIN-Synthetic.0001") == "10.5555/scholarchain-synthetic.0001"
    # identifiers-v2: the 'doi:' label is not percent-decoded (DOI Handbook 3.5 "Visual Media").
    assert sc.doi_normalize("doi:10.1000/ABC%2Fdef") == "10.1000/abc%2fdef"
    assert sc.doi_normalize("https://doi.org/10.1000/ABC%2Fdef") == "10.1000/abc/def"
    assert sc.doi_normalize("http://dx.doi.org/10.1007/978-0-387-31439-6_539") == "10.1007/978-0-387-31439-6_539"
    assert sc.doi_normalize("https://example.org/10.1/x") is None
    assert sc.doi_normalize("11.1000/abc") is None
    # Only Basic Latin letters are case-folded.
    assert sc.doi_normalize("10.1/ÄB") == "10.1/Äb"


@case
def doi_url_form_rejects_malformed_escapes_and_invalid_utf8():
    for bad in ("https://doi.org/10.5555/a%zz", "https://doi.org/10.5555/a%4", "https://doi.org/10.5555/a%",
                "http://dx.doi.org/10.5555/a%G1", "https://doi.org/10.5555/a%C3%28", "https://doi.org/10.5555/a%FF",
                "https://doi.org/10.5555/a%ED%A0%80"):
        assert sc.doi_normalize(bad) is None, f"accepted {bad!r}"
    # Valid escapes decode once, as UTF-8.
    assert sc.doi_normalize("https://doi.org/10.1006/%C3%A1.guti%C3%A9rrez") == "10.1006/á.gutiérrez"
    assert sc.doi_normalize("https://doi.org/10.1000/456%23789") == "10.1000/456#789"


@case
def doi_bare_and_label_forms_keep_literal_percent():
    # Mirrors core Doi.normalize: only resolver URLs are decoded; '%' in a bare name is literal.
    assert sc.doi_normalize("10.5555/a%zz") == "10.5555/a%zz"
    assert sc.doi_normalize("10.5555/a%41") == "10.5555/a%41"
    assert sc.doi_normalize("doi:10.5555/A%41") == "10.5555/a%41"
    assert sc.doi_normalize("DOI:10.5555/x") == "10.5555/x"


@case
def doi_normalization_is_idempotent():
    # Review finding: 10.5555/a%2541 used to decode to a%41 and then fail the canonical check.
    assert sc.doi_normalize("https://doi.org/10.5555/a%2541") == "10.5555/a%41"
    assert sc.doi_is_canonical("10.5555/a%41")
    inputs = ["https://doi.org/10.5555/a%2541", "10.5555/a%2541", "doi:10.1/X%2FY", "https://doi.org/10.1/X%2FY",
              "HTTPS://DOI.ORG/10.1/ABC", "  10.1007/978-0-387-31439-6_539\t", "10.1/ÄB", "https://doi.org/10.1/%25%25",
              "10.1002/(SICI)1097-4571(199806)49:8<693::AID-ASI4>3.0.CO;2-0"]
    for x in inputs:
        n = sc.doi_normalize(x)
        assert n is not None, f"rejected {x!r}"
        assert sc.doi_normalize(n) == n, f"not a fixed point: {x!r} -> {n!r} -> {sc.doi_normalize(n)!r}"
        assert sc.doi_is_canonical(n)


@case
def doi_ascii_digits_and_unicode_whitespace():
    assert sc.doi_normalize("10.١٢٣٤/x") is None, "Arabic-Indic digits accepted"
    assert sc.doi_normalize("https://doi.org/10.%D9%A1%D9%A2/x") is None, "decoded Arabic-Indic digits accepted"
    assert sc.doi_normalize("10.１２/x") is None, "fullwidth digits accepted"
    for ws in ("\u00a0", "\u2007", "\u202f", "\u3000", "\u2028", "\u2029", "\u0085", "\u001f", "\u007f"):
        assert sc.doi_normalize(f"10.1234/a{ws}b") is None, f"accepted inner U+{ord(ws):04X}"
    assert sc.doi_normalize("https://doi.org/10.1234/a%C2%A0b") is None, "decoded NBSP accepted"
    # Trim mirrors Java String.trim: <= U+0020 only. A leading NBSP is not trimmed, so it is rejected.
    assert sc.doi_normalize("\u00a010.1234/x") is None
    assert sc.doi_normalize(" \t10.1234/X\r\n") == "10.1234/x"
    # Prefix match folds ASCII only: U+017F LONG S is not 's'.
    assert sc.doi_normalize("http\u017f://doi.org/10.1/x") is None


@case
def ascii_dialect_for_other_identifiers():
    rules = sc.load_identifier_rules()
    assert yaml.safe_load(sc.IDENTIFIERS_YAML.read_text(encoding="utf-8"))["regex_dialect"]["name"] == "ASCII"
    assert not sc.orcid_valid("\u0660\u0660\u0660\u0660-0002-9834-9600"), "Arabic-Indic ORCID digits accepted"
    assert not sc.check_identifier("oci", "\u0661-2", rules)
    assert not sc.check_identifier("omid", "omid:br/\u0661\u0662", rules)
    assert not sc.check_identifier("openalex_id", "W\u0661\u0662", rules)
    assert not sc.check_identifier("dblp_key", "conf/a\u00a0b/X1", rules), "NBSP in dblp key accepted"
    assert not sc.check_identifier("dblp_key", "conf/a\u2028b/X1", rules)
    assert sc.check_identifier("dblp_key", "journals/cacm/Knuth74", rules)


@case
def doi_matches_core_contract_vectors():
    # Transcribed from modules/core/src/test/scala/scholarchain/core/ids/ExternalIdentifierSuite.scala
    # (owner domain-engineer) on 2026-10-21, so the dataset gate and core accept the same DOIs.
    syn = "10.5555/scholarchain-synthetic.0001"
    vectors = {
        "https://doi.org/10.5555/SCHOLARCHAIN-SYNTHETIC.0001": syn,
        "http://doi.org/10.5555/scholarchain-synthetic.0001": syn,
        "https://dx.doi.org/10.5555/scholarchain-synthetic.0001": syn,
        "HTTP://DX.DOI.ORG/10.5555/Scholarchain-Synthetic.0001": syn,
        "doi:10.5555/scholarchain-synthetic.0001": syn,
        "DOI:10.5555/scholarchain-synthetic.0001": syn,
        "  10.5555/scholarchain-synthetic.0001  ": syn,
        "https://doi.org/10.5555/a%2Fb": "10.5555/a/b",
        "https://doi.org/10.5555/caf%C3%A9": "10.5555/café",
        "http://dx.doi.org/10.5555/a%25b": "10.5555/a%b",
        "10.5555/CAFÉ": "10.5555/cafÉ",
        "10.5555/a%2Fb": "10.5555/a%2fb",
        "10.5555/a%2541": "10.5555/a%2541",
        "doi:10.5555/a%2541": "10.5555/a%2541",
        "DOI:10.5555/a%zz": "10.5555/a%zz",
        "10.5555/a%": "10.5555/a%",
        "https://doi.org/10.5555/a%zz": None,
        "https://doi.org/10.5555/a%4": None,
        "https://doi.org/10.5555/a%C3": None,
        "https://doi.org/10.5555/a%\u0664\u0661": None,
        "https://doi.org/10.5555/a%20b": None,
        "http\u017f://doi.org/10.5555/x": None,
        "10.5555/x\ud800": None,
        "https://doi.org/10.5555/x\udc00y": None,
        "10.5555/\U0001F600": "10.5555/\U0001F600",
        "11.5555/x": None, "10.5555/": None, "10./x": None, "10.55a5/x": None,
        "10.5555/a b": None, "10.5555/a\u00a0b": None, "": None, None: None,
        "10.5555.1/x": "10.5555.1/x",
    }
    for raw, want in vectors.items():
        got = sc.doi_normalize(raw)
        assert got == want, f"doi_normalize({raw!r}) = {got!r}, core expects {want!r}"
    assert sc.doi_is_canonical(syn) and sc.doi_is_canonical("10.5555/a%2541") and sc.doi_is_canonical("10.5555/a%41")
    for x in ("10.5555/SCHOLARCHAIN-SYNTHETIC.0001", "doi:10.5555/x", "https://doi.org/10.5555/x"):
        assert not sc.doi_is_canonical(x), x
    for x in ("https://doi.org/10.5555/a%252541", "HTTPS://DX.DOI.ORG/10.5555/A%25B", "https://doi.org/10.5555/doi%3A10.1%2Fx",
              "10.5555/x#y?z", "  doi:10.5555/SCHOLARCHAIN-SYNTHETIC.0001 "):
        n = sc.doi_normalize(x)
        assert n is not None and sc.doi_normalize(n) == n, f"{x!r} -> {n!r}"


@case
def doi_orchestrator_relayed_core_rule_examples():
    # Core's final rule as relayed by the orchestrator (2026-10-21), example by example.
    assert sc.doi_normalize("10.5555/a%2541") == "10.5555/a%2541"
    assert sc.doi_normalize("https://doi.org/10.5555/a%2541") == "10.5555/a%41"
    assert sc.doi_normalize("10.5555/a%zz") == "10.5555/a%zz"
    assert sc.doi_normalize("https://doi.org/10.5555/a%zz") is None
    assert sc.doi_normalize("https://doi.org/10.5555/a%20b") is None
    assert sc.doi_normalize("info:doi/10.5555/x") is None
    assert sc.doi_normalize("urn:doi:10.5555/x") is None
    assert sc.doi_normalize("https://doi.org/10.5555/x?y#z") == "10.5555/x?y#z"
    # ASCII-only prefix folding: U+212A KELVIN SIGN is not 'k', U+017F LONG S is not 's'.
    assert sc.doi_normalize("http\u017f://doi.org/10.5555/x") is None
    assert sc.doi_normalize("doi:10.5555/\u212a") == "10.5555/\u212a"
    # Trim is Java String.trim: a leading U+2003 EM SPACE is not trimmed, so the value is rejected.
    assert sc.doi_normalize("\u200310.5555/x") is None


@case
def doi_url_quote_encodes_reserved_characters():
    sici = "10.1002/(sici)1097-4571(199806)49:8<693::aid-asi4>3.0.co;2-0"
    q = sc.doi_url_quote(sici, keep_slash=True)
    assert q == "10.1002/%28sici%291097-4571%28199806%2949%3A8%3C693%3A%3Aaid-asi4%3E3.0.co%3B2-0", q
    assert sc.doi_url_quote("10.1000/456#789", keep_slash=True) == "10.1000/456%23789"  # DOI Handbook 3.8 example
    assert sc.doi_url_quote("10.1/a?b%c d", keep_slash=True) == "10.1/a%3Fb%25c%20d"
    assert sc.doi_url_quote("10.1000/456#789", keep_slash=False) == "10.1000%2F456%23789"
    assert sc.doi_url_quote("10.1006/á", keep_slash=True) == "10.1006/%C3%A1"
    from urllib.parse import unquote
    for d in (sici, "10.1000/456#789", "10.1/a?b%c d"):
        assert unquote(sc.doi_url_quote(d, keep_slash=False)) == d


@case
def doi_cache_key_is_injective_and_normalized():
    import re as _re
    k = sc.doi_cache_key
    # Review round 2, finding B: the old tr '/:' '__' mapping sent both of these to 10.1002_a_b.
    assert k("10.1002/a:b") == "10.1002%2Fa%3Ab", k("10.1002/a:b")
    assert k("10.1002/a/b") == "10.1002%2Fa%2Fb", k("10.1002/a/b")
    assert k("10.1002/a_b") == "10.1002%2Fa_b"
    assert k("10.1002/a%3Ab") == "10.1002%2Fa%253ab"  # bare names are not decoded; a literal '%' is encoded, so no escape aliasing
    # Case and resolver-prefix variants of one DOI share one key.
    variants = ["10.1007/978-0-387-31439-6_539", "10.1007/978-0-387-31439-6_539".upper(),
                "doi:10.1007/978-0-387-31439-6_539", "https://doi.org/10.1007/978-0-387-31439-6_539",
                "http://dx.doi.org/10.1007%2F978-0-387-31439-6_539", "  10.1007/978-0-387-31439-6_539 "]
    assert {k(v) for v in variants} == {"10.1007%2F978-0-387-31439-6_539"}, {k(v) for v in variants}
    assert k("not-a-doi") is None and k("") is None
    # Distinct normalized DOIs give distinct, filename-safe keys.
    dois = ["10.1002/a:b", "10.1002/a/b", "10.1002/a_b", "10.1002/a%3Ab", "10.1002/A:B".lower() + "c",
            "10.1002/(sici)1097-4571(199806)49:8<693::aid-asi4>3.0.co;2-0", "10.1000/456#789",
            "10.1006/\u00e1", "10.1006/a\u00e1", "10.1/" + "x" * 300, "10.1/" + "x" * 301]
    keys = [k(d) for d in dois]
    assert len(set(keys)) == len(dois), keys
    for key in keys:
        assert _re.fullmatch(r"[A-Za-z0-9._~%-]+", key) and len(key) <= sc.DOI_CACHE_KEY_MAX + 7, key
        assert key not in (".", "..")
    # Over-long keys fall back to a SHA-256 of the normalized DOI, in a namespace quoted keys never use.
    import hashlib as _h
    assert k("10.1/" + "X" * 300) == "sha256-" + _h.sha256(("10.1/" + "x" * 300).encode()).hexdigest()
    assert all(not key.startswith("sha256-") for key in keys[:9])


@case
def openalex_and_other_id_rules():
    rules = sc.load_identifier_rules()
    assert sc.check_identifier("openalex_id", "https://openalex.org/W4239821858", rules)
    assert sc.check_identifier("openalex_id", "a5046807098", rules), "OpenAlex IDs are case-insensitive"
    assert not sc.check_identifier("openalex_id", "X123", rules)
    assert sc.check_identifier("omid", "omid:br/06202769680", rules)
    assert sc.check_identifier("oci", "06010056890-06202769680", rules)
    assert sc.check_identifier("dblp_key", "reference/vision/Pont14b", rules)
    assert not sc.check_identifier("dblp_key", "no-slash-key", rules)


# --- samples -----------------------------------------------------------------------------

def sample_root() -> Path:
    td = Path(tempfile.mkdtemp(prefix="sc-samples-"))
    shutil.copytree(sc.DATASETS_DIR / "samples", td / "datasets" / "samples")
    shutil.copy(MANIFEST, td / "manifest.yaml")
    return td


def residecar(root: Path, rel: str):
    p = root / rel
    prov = root / (rel + ".provenance.yaml")
    d = yaml.safe_load(prov.read_text(encoding="utf-8"))
    d["sha256"] = sc.sha256_of(p)
    prov.write_text(yaml.safe_dump(d), encoding="utf-8")


def sample_errors(root: Path) -> list[str]:
    return sc.validate_samples(root / "manifest.yaml", root=root)[0]


@case
def real_samples_pass():
    errs, n = sc.validate_samples(MANIFEST)
    assert errs == [], errs
    assert n >= 15, f"expected at least 15 sample files, found {n}"


@case
def rejects_tampered_sample():
    root = sample_root()
    try:
        p = root / "datasets/samples/dblp/dblp-2026-10-03-head-sample.xml"
        p.write_bytes(p.read_bytes().replace(b"Surface Roughness", b"Surface Smoothness"))
        assert any("sha256 does not match" in e for e in sample_errors(root))
    finally:
        shutil.rmtree(root)


@case
def rejects_orcid_sample_with_email():
    root = sample_root()
    try:
        rel = "datasets/samples/orcid/summaries-2025/0000-0001-5001-3000.xml"
        p = root / rel
        t = p.read_text(encoding="utf-8")
        assert "</record:record>" in t
        t = t.replace("</record:record>", '<email:email visibility="public"><email:email>x</email:email></email:email></record:record>')
        p.write_text(t, encoding="utf-8")
        residecar(root, rel)
        errs = sample_errors(root)
        assert any("must not contain a public e-mail element" in e for e in errs), errs
    finally:
        shutil.rmtree(root)


@case
def rejects_synthetic_flag_mismatch_and_missing_label():
    root = sample_root()
    try:
        rel = "datasets/samples/crossref/works-synthetic-sample.jsonl"
        p = root / rel
        p.write_text(p.read_text(encoding="utf-8").replace("SYNTHETIC SAMPLE", "sample"), encoding="utf-8")
        residecar(root, rel)
        prov = root / (rel + ".provenance.yaml")
        d = yaml.safe_load(prov.read_text(encoding="utf-8"))
        d["synthetic"] = False
        prov.write_text(yaml.safe_dump(d), encoding="utf-8")
        errs = sample_errors(root)
        assert any("synthetic flag differs" in e for e in errs), errs
        assert any("must say SYNTHETIC" in e for e in errs), errs
    finally:
        shutil.rmtree(root)


@case
def rejects_abstract_in_openalex_sample():
    root = sample_root()
    try:
        rel = "datasets/samples/openalex/works-linked-to-dblp-sample.jsonl"
        p = root / rel
        lines = p.read_text(encoding="utf-8").splitlines()
        lines[0] = lines[0][:-1] + ', "abstract_inverted_index": {"x": [0]}}'
        p.write_text("\n".join(lines) + "\n", encoding="utf-8")
        residecar(root, rel)
        assert any("abstracts must be stripped" in e for e in sample_errors(root))
    finally:
        shutil.rmtree(root)


@case
def rejects_invalid_orcid_in_dblp_sample_unless_marked():
    root = sample_root()
    try:
        rel = "datasets/samples/dblp/dblp-2026-10-03-head-sample.xml"
        p = root / rel
        p.write_bytes(p.read_bytes().replace(b'orcid="0000-0002-9834-9600"', b'orcid="0000-0002-9834-9601"'))
        residecar(root, rel)
        assert any("invalid ORCID 0000-0002-9834-9601" in e for e in sample_errors(root))
    finally:
        shutil.rmtree(root)


@case
def every_dblp_sample_declares_the_pinned_dtd():
    m = base_manifest()["datasets"]["dblp"]
    pinned = m["schema"]["dtd"]["system_id"]
    for s in m["samples"]:
        text = (sc.REPO_ROOT / s["path"]).read_bytes().decode("latin-1")
        assert sc.dblp_doctype_system_id(text) == pinned, s["path"]


@case
def rejects_dblp_sample_with_other_doctype():
    root = sample_root()
    try:
        rel = "datasets/samples/dblp/dblp-synthetic-coauthorship-sample.xml"
        p = root / rel
        p.write_bytes(p.read_bytes().replace(b'SYSTEM "dblp-2023-06-28.dtd"', b'SYSTEM "dblp.dtd"'))
        residecar(root, rel)
        errs = sample_errors(root)
        assert any("DOCTYPE system ID 'dblp.dtd' is not the pinned DTD 'dblp-2023-06-28.dtd'" in e for e in errs), errs
    finally:
        shutil.rmtree(root)


@case
def rejects_dblp_sample_without_doctype():
    root = sample_root()
    try:
        rel = "datasets/samples/dblp/dblp-2026-10-03-head-sample.xml"
        p = root / rel
        p.write_bytes(p.read_bytes().replace(b'<!DOCTYPE dblp SYSTEM "dblp-2023-06-28.dtd">', b""))
        residecar(root, rel)
        errs = sample_errors(root)
        assert any("no <!DOCTYPE dblp SYSTEM" in e for e in errs), errs
    finally:
        shutil.rmtree(root)


# --- samplers ----------------------------------------------------------------------------

class _Args:
    def __init__(self, **kw):
        self.__dict__.update(kw)


@case
def dblp_select_is_deterministic_and_tolerates_truncation():
    src = (sc.DATASETS_DIR / "samples/dblp/dblp-synthetic-coauthorship-sample.xml").read_bytes()
    gz = gzip.compress(src)
    truncated = gz[: int(len(gz) * 0.85)]
    with tempfile.TemporaryDirectory() as td:
        outs = []
        for i, data in enumerate([gz, gz, truncated]):
            f = Path(td) / f"in{i}.gz"
            f.write_bytes(data)
            o, ids = Path(td) / f"o{i}.xml", Path(td) / f"o{i}.tsv"
            rc = sc.cmd_dblp_select(_Args(prefix_gz=str(f), out=str(o), ids=str(ids), per_category=2, max_records=50))
            assert rc == 0
            outs.append((o.read_bytes(), ids.read_text()))
        assert outs[0] == outs[1], "same input produced different samples"
        full_keys = {ln.split("\t")[0] for ln in outs[0][1].splitlines()[1:]}
        trunc_keys = {ln.split("\t")[0] for ln in outs[2][1].splitlines()[1:]}
        assert trunc_keys and trunc_keys < full_keys, f"truncated prefix should yield a non-empty strict subset: {trunc_keys} vs {full_keys}"
        assert outs[2][0].rstrip().endswith(b"</dblp>")


@case
def orcid_select_excludes_email_records():
    def member(oid: str, body: str) -> tuple[str, bytes]:
        x = (f'<?xml version="1.0" encoding="UTF-8"?><record:record><common:path>{oid}</common:path>'
             f"<personal-details:given-names>A</personal-details:given-names>{body}</record:record>")
        return f"ORCID_T/000/{oid}.xml", x.encode()

    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode="w:gz") as tf:
        for name, data in [member("0000-0000-0000-0028", '<email:emails path="/x"/><other-name:content>B</other-name:content>'),
                           member("0000-0000-0000-0036", '<email:emails><email:email visibility="public">x</email:email></email:emails><other-name:content>C</other-name:content>')]:
            ti = tarfile.TarInfo(name)
            ti.size = len(data)
            tf.addfile(ti, io.BytesIO(data))
    with tempfile.TemporaryDirectory() as td:
        f = Path(td) / "h.tgz"
        f.write_bytes(buf.getvalue())
        rc = sc.cmd_orcid_select(_Args(prefix_gz=str(f), outdir=str(Path(td) / "o"), ids=str(Path(td) / "ids.tsv"),
                                       max_records=6, max_record_bytes=40000))
        assert rc == 0
        kept = sorted(p.name for p in (Path(td) / "o").iterdir())
        assert kept == ["0000-0000-0000-0028.xml"], kept


# --- ER gold-candidate sample (rule er-sample-v1) -----------------------------------------

ER_DIR = sc.DATASETS_DIR / "samples" / "er-gold-v1"


def _tsv_col(path: Path, col: str) -> list[str]:
    lines = path.read_text(encoding="utf-8").splitlines()
    i = lines[0].split("\t").index(col)
    return [ln.split("\t")[i] for ln in lines[1:] if ln.strip()]


@case
def er_gold_sample_is_real_linked_disjoint_and_bounded():
    dblp = ER_DIR / "dblp/dblp-2026-10-03-er-sample-v1.ids.tsv"
    keys, dois = _tsv_col(dblp, "dblp_key"), _tsv_col(dblp, "doi")
    assert len(keys) == len(set(keys)) == 46, len(keys)
    # Disjoint from the existing head sample and from every synthetic dblp record.
    assert not set(keys) & set(_tsv_col(sc.DATASETS_DIR / "samples/dblp/dblp-2026-10-03-head-sample.ids.tsv", "dblp_key"))
    assert not set(keys) & set(_tsv_col(sc.DATASETS_DIR / "samples/dblp/dblp-synthetic-coauthorship-sample.ids.tsv", "dblp_key"))
    # Same DOIs in the Crossref and OpenAlex files (cross-source overlap by construction).
    cr = _tsv_col(ER_DIR / "crossref/works-er-sample-v1.ids.tsv", "doi")
    oa = [sc.doi_normalize(d) for d in _tsv_col(ER_DIR / "openalex/works-er-sample-v1.ids.tsv", "doi")]
    assert {sc.doi_normalize(d) for d in cr} == set(dois), "Crossref DOIs differ from the dblp sample DOIs"
    assert set(oa) <= set(dois) and len(oa) == len(set(oa)) >= 40
    # Every sidecar says synthetic: false on its own exact line (the ER tools require that).
    for side in ER_DIR.rglob("*.provenance.yaml"):
        flags = [ln for ln in side.read_text(encoding="utf-8").splitlines() if ln.strip().startswith("synthetic:")]
        assert flags == ["synthetic: false"], (side, flags)
    # Ranks are the documented SHA-256(seed|key) values and ascending in the chosen order.
    ranks = dict(zip(keys, _tsv_col(dblp, "selection_rank_sha256")))
    for k, r in ranks.items():
        assert r == sc._er_rank("scholarchain-er-sample-v1", k), k
    # Bounds: tighter than the 5 MiB per-file and 20 MiB total limits.
    sizes = [f.stat().st_size for f in ER_DIR.rglob("*") if f.is_file()]
    assert max(sizes) <= 655360 and sum(sizes) <= 1572864, (max(sizes), sum(sizes))


@case
def er_candidates_rank_is_deterministic_excludes_keys_and_ignores_names():
    def rec(key, extra=""):
        return (f'<incollection mdate="2020-01-01" key="{key}"><author>A B</author><title>T.</title>'
                f'<year>2014</year><ee>https://doi.org/10.1007/x_{key[-1]}</ee>{extra}</incollection>')
    doc = ('<?xml version="1.0" encoding="ISO-8859-1"?>\n<!DOCTYPE dblp SYSTEM "dblp-2023-06-28.dtd">\n<dblp>\n'
           + "\n".join(rec(f"reference/t/K{i}") for i in range(6))
           + '\n<incollection mdate="2020-01-01" key="reference/t/NoDoi"><author>A</author><year>2014</year></incollection>'
           + '\n<data mdate="2020-01-01" key="data/t/D1"><author>A</author><year>2014</year><ee>https://doi.org/10.1/d</ee></data>\n</dblp>\n')
    with tempfile.TemporaryDirectory() as td:
        f, ex = Path(td) / "in.gz", Path(td) / "ex.tsv"
        f.write_bytes(gzip.compress(doc.encode("latin-1")))
        ex.write_text("dblp_key\nreference/t/K0\n", encoding="utf-8")
        outs = []
        for _ in range(2):
            buf = io.StringIO()
            old, sys.stdout = sys.stdout, buf
            try:
                rc = sc.cmd_dblp_er_candidates(_Args(prefix_gz=str(f), seed="s", limit=10, exclude_ids=[str(ex)]))
            finally:
                sys.stdout = old
            assert rc == 0
            outs.append(buf.getvalue())
        assert outs[0] == outs[1]
        rows = [ln.split("\t") for ln in outs[0].splitlines()]
        assert [r[1] for r in rows] == sorted((r[1] for r in rows), key=lambda k: sc._er_rank("s", k))
        assert {r[1] for r in rows} == {f"reference/t/K{i}" for i in range(1, 6)}, rows
        # A different seed gives a different order (the order really comes from the seed).
        buf = io.StringIO()
        old, sys.stdout = sys.stdout, buf
        try:
            sc.cmd_dblp_er_candidates(_Args(prefix_gz=str(f), seed="other", limit=10, exclude_ids=[str(ex)]))
        finally:
            sys.stdout = old
        assert buf.getvalue() != outs[0]


@case
def sample_cap_override_is_bounded_and_group_cap_is_enforced():
    root = sample_root()
    try:
        m = yaml.safe_load((root / "manifest.yaml").read_text(encoding="utf-8"))
        entry = next(s for s in m["datasets"]["crossref"]["samples"] if s["path"].endswith("works-er-sample-v1.jsonl"))
        entry["max_bytes"] = 100  # below the default cap: refused
        (root / "manifest.yaml").write_text(yaml.safe_dump(m), encoding="utf-8")
        assert any("max_bytes must be an integer within" in e for e in sample_errors(root))
        entry["max_bytes"] = sc.SAMPLE_HARD_CEILING_BYTES + 1  # above the ceiling: refused
        (root / "manifest.yaml").write_text(yaml.safe_dump(m), encoding="utf-8")
        assert any("max_bytes must be an integer within" in e for e in sample_errors(root))
        entry["max_bytes"] = 262145
        (root / "manifest.yaml").write_text(yaml.safe_dump(m), encoding="utf-8")
        assert any("exceeds sample cap 262145" in e for e in sample_errors(root)), "a 368 KB file must exceed a 262145 cap"
        entry["max_bytes"] = 655360
        m["conventions"]["sample_group_caps"] = {"datasets/samples/er-gold-v1": 1000}
        (root / "manifest.yaml").write_text(yaml.safe_dump(m), encoding="utf-8")
        assert any("exceeds group cap 1000" in e for e in sample_errors(root))
    finally:
        shutil.rmtree(root)


def main() -> int:
    width = max(len(n) for n, _, _ in RESULTS)
    failed = 0
    for name, ok, msg in RESULTS:
        print(f"{'PASS' if ok else 'FAIL'} {name.ljust(width)}" + ("" if ok else f"\n     {msg}"))
        failed += 0 if ok else 1
    print(f"validator self-tests: {len(RESULTS) - failed} passed, {failed} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
