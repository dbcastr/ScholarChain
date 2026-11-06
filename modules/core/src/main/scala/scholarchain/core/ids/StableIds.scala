package scholarchain.core.ids

import scholarchain.core.ids.Hashing.{int, opt, seq, str}
import scholarchain.core.model.{
  EvidenceType,
  GraphEdgeType,
  IdempotentOperation,
  MatchEntityKind,
  SourceType
}

/**
 * Canonical total order on identifiers: lexicographic by Unicode code point (equivalently, by
 * unsigned UTF-8 bytes). It deliberately differs from `String.compareTo` (UTF-16 code units), which
 * orders supplementary characters inconsistently with UTF-8 byte order in other runtimes.
 */
object IdOrdering extends Ordering[String] {
  def compare(a: String, b: String): Int = {
    var i = 0
    var j = 0
    var result = 0
    while (result == 0 && i < a.length && j < b.length) {
      val ca = a.codePointAt(i)
      val cb = b.codePointAt(j)
      result = Integer.compare(ca, cb)
      i += Character.charCount(ca)
      j += Character.charCount(cb)
    }
    if (result != 0) result
    else Integer.compare(if (i < a.length) 1 else 0, if (j < b.length) 1 else 0)
  }

  /** Sorted, duplicate-free copy. */
  def canonicalSet(ids: Vector[String]): Vector[String] = ids.distinct.sorted(this)
}

/**
 * Version labels for schemas, policies, prompts, and algorithms: lowercase words joined by '-',
 * ending in `-v<positive integer>` (for example `er-v1`, `work-v1`, `fusion-v1`).
 */
object VersionLabel {
  private val Grammar = """[a-z][a-z0-9]*(-[a-z0-9]+)*-v[1-9][0-9]*""".r
  def isValid(s: String): Boolean = s != null && Grammar.pattern.matcher(s).matches()
}

/** Git commit SHAs recorded as code versions: 40 lowercase hex characters. */
object GitSha {
  private val Grammar = """[0-9a-f]{40}""".r
  def isValid(s: String): Boolean = s != null && Grammar.pattern.matcher(s).matches()
}

/** Shared shape helpers. */
private[ids] object Shapes {

  /** Non-empty, free of whitespace and control characters. */
  def isToken(s: String): Boolean =
    s != null && s.nonEmpty && !s.exists(c => IdText.isForbiddenChar(c))

  /** `<prefix><versionLabel>:<hex64>` */
  def isVersionedHash(id: String, prefix: String): Boolean =
    id != null && id.startsWith(prefix) && {
      val rest = id.substring(prefix.length)
      val colon = rest.indexOf(':')
      colon > 0 && VersionLabel.isValid(rest.substring(0, colon)) &&
      Hashing.isHex64(rest.substring(colon + 1))
    }

  /** `<prefix><hex64>` */
  def isPrefixedHash(id: String, prefix: String): Boolean =
    id != null && id.startsWith(prefix) && Hashing.isHex64(id.substring(prefix.length))

  def require(cond: Boolean, msg: => String): Either[String, Unit] =
    if (cond) Right(()) else Left(msg)
}

/**
 * Work IDs: namespace plus authoritative source ID.
 *   - `doi:<canonical DOI>`
 *   - `dblp:<dblp key>`
 *   - `openalex:W<digits>`
 *   - `omid:br/<digits>` (the OMID itself)
 *   - `sc-work:<policyVersion>:<hex64>` when no authoritative ID exists
 * Preference when several are known: DOI, then dblp key, then OpenAlex work ID, then OMID.
 */
object WorkId {
  val DoiPrefix = "doi:"
  val DblpPrefix = "dblp:"
  val OpenAlexPrefix = "openalex:"
  val FallbackPrefix = "sc-work:"
  val FallbackDomainTag = "scholarchain:work:v1"

  def fromDoi(raw: String): Option[String] = Doi.normalize(raw).map(DoiPrefix + _)

  def fromDblpKey(key: String): Option[String] =
    if (DblpKey.isValid(key)) Some(DblpPrefix + key) else None

  def fromOpenAlex(raw: String): Option[String] =
    OpenAlexId.normalize(raw, OpenAlexEntity.Work).map(OpenAlexPrefix + _)

  def fromOmid(raw: String): Option[String] =
    if (raw != null && Omid.isBibliographicResource(raw)) Some(raw) else None

  /**
   * Fallback ID: SHA-256 over
   * `["scholarchain:work:v1", policyVersion, normalizedTitle, opt(year), seq(normalizedAuthorNames)]`.
   * The caller supplies already-normalized title and author names; this function does not normalize
   * text.
   */
  def fromBibliographicFields(
      policyVersion: String,
      normalizedTitle: String,
      year: Option[Int],
      normalizedAuthorNames: Vector[String]
  ): Either[String, String] =
    for {
      _ <- Shapes.require(VersionLabel.isValid(policyVersion), s"invalid policy version")
      _ <- Shapes.require(
        normalizedTitle != null && normalizedTitle.trim.nonEmpty,
        "normalized title is empty"
      )
      _ <- Shapes.require(
        normalizedAuthorNames.forall(n => n != null && n.nonEmpty),
        "empty author name"
      )
    } yield FallbackPrefix + policyVersion + ":" + Hashing.digest(
      FallbackDomainTag,
      Vector(
        str(policyVersion),
        str(normalizedTitle),
        opt(year.map(_.toString)),
        seq(normalizedAuthorNames)
      )
    )

  /**
   * The preferred authoritative work ID. A supplied identifier that is invalid is an error, not a
   * reason to fall through to a weaker identifier. `Right(None)` means no identifier was supplied.
   */
  def preferred(
      doi: Option[String],
      dblpKey: Option[String],
      openAlexWorkId: Option[String],
      omid: Option[String]
  ): Either[String, Option[String]] = {
    def check(name: String, raw: Option[String], f: String => Option[String]) =
      raw match {
        case None => Right(None)
        case Some(v) => f(v).map(Some(_)).toRight(s"invalid $name")
      }
    for {
      d <- check("DOI", doi, fromDoi)
      k <- check("dblp key", dblpKey, fromDblpKey)
      o <- check("OpenAlex work ID", openAlexWorkId, fromOpenAlex)
      m <- check("OMID", omid, fromOmid)
    } yield d.orElse(k).orElse(o).orElse(m)
  }

  def isValid(id: String): Boolean =
    id != null && {
      if (id.startsWith(DoiPrefix)) Doi.isCanonical(id.substring(DoiPrefix.length))
      else if (id.startsWith(DblpPrefix)) DblpKey.isValid(id.substring(DblpPrefix.length))
      else if (id.startsWith(OpenAlexPrefix))
        OpenAlexId.kindOf(id.substring(OpenAlexPrefix.length)).contains(OpenAlexEntity.Work)
      else if (id.startsWith("omid:")) Omid.isBibliographicResource(id)
      else Shapes.isVersionedHash(id, FallbackPrefix)
    }
}

/**
 * Researcher IDs.
 *   - `orcid:<canonical ORCID iD>` when an ORCID is validated (checksum) for the identity.
 *   - `sc-researcher:<policyVersion>:<hex64>` otherwise: SHA-256 over
 *     `["scholarchain:researcher:v2", policyVersion, AnchorPolicyVersion, anchorMentionId]`.
 *
 * Anchor policy `anchor-source-priority-v1` (human decision, Phase 03): the anchor is the smallest
 * member mention ID under IdOrdering among the cluster's mentions from the highest-priority source
 * present, with priority dblp > openalex > crossref > orcid > opencitations. A mention from a
 * lower-priority source never moves the anchor, so enrichment from Crossref (whose IDs sort before
 * `mention:dblp:`) does not change a dblp-anchored researcher ID. The priority list and its label
 * are part of the ID formula: changing either changes researcher IDs and requires a new label.
 *
 * OpenAlex author IDs are candidate evidence, not canonical identity, and are never researcher IDs.
 */
object ResearcherId {
  val OrcidPrefix = "orcid:"
  val ClusterPrefix = "sc-researcher:"
  val ClusterDomainTag = "scholarchain:researcher:v2"

  /** Frozen label of the anchor policy below; it is hashed into every cluster researcher ID. */
  val AnchorPolicyVersion = "anchor-source-priority-v1"

  /** Anchor source priority for `AnchorPolicyVersion`, highest first. Covers every SourceType. */
  val AnchorSourcePriority: Vector[SourceType] = Vector(
    SourceType.Dblp,
    SourceType.OpenAlex,
    SourceType.Crossref,
    SourceType.Orcid,
    SourceType.OpenCitations
  )

  def fromOrcid(raw: String): Option[String] = Orcid.normalize(raw).map(OrcidPrefix + _)

  /**
   * The anchor mention of a cluster: among the members whose source has the highest priority in
   * `AnchorSourcePriority`, the smallest mention ID under IdOrdering.
   */
  def anchorOf(memberMentionIds: Vector[String]): Either[String, String] = {
    val parsed = memberMentionIds.map(id => id -> AuthorMentionId.parse(id))
    for {
      _ <- Shapes.require(memberMentionIds.nonEmpty, "cluster has no member mentions")
      _ <- Shapes.require(parsed.forall(_._2.isDefined), "malformed member mention ID")
    } yield {
      val rank = parsed.map { case (id, p) =>
        val r = AnchorSourcePriority.indexOf(p.get._1)
        id -> (if (r < 0) AnchorSourcePriority.size else r)
      }
      val best = rank.map(_._2).min
      rank.collect { case (id, r) if r == best => id }.min(IdOrdering)
    }
  }

  def forCluster(
      policyVersion: String,
      memberMentionIds: Vector[String]
  ): Either[String, String] =
    for {
      _ <- Shapes.require(VersionLabel.isValid(policyVersion), "invalid policy version")
      anchor <- anchorOf(memberMentionIds)
    } yield ClusterPrefix + policyVersion + ":" +
      Hashing.digest(
        ClusterDomainTag,
        Vector(str(policyVersion), str(AnchorPolicyVersion), str(anchor))
      )

  def isValid(id: String): Boolean =
    id != null && {
      if (id.startsWith(OrcidPrefix)) Orcid.isCanonical(id.substring(OrcidPrefix.length))
      else Shapes.isVersionedHash(id, ClusterPrefix)
    }

  /** The ORCID iD embedded in an `orcid:` researcher ID. */
  def orcidOf(id: String): Option[String] =
    if (isValid(id) && id.startsWith(OrcidPrefix)) Some(id.substring(OrcidPrefix.length)) else None
}

/**
 * Author-mention IDs: `mention:<sourceType>:<sourceRecordId>#<position>`, with the 1-based author
 * position in the source record. The position is the text after the last '#'.
 */
object AuthorMentionId {
  val Prefix = "mention:"

  def of(source: SourceType, sourceRecordId: String, position: Int): Either[String, String] =
    for {
      _ <- Shapes.require(Shapes.isToken(sourceRecordId), "malformed source record ID")
      _ <- Shapes.require(position >= 1, "author position must be >= 1")
    } yield s"$Prefix${source.wire}:$sourceRecordId#$position"

  /** (source, sourceRecordId, position) of a valid mention ID. */
  def parse(id: String): Option[(SourceType, String, Int)] =
    if (id == null || !id.startsWith(Prefix)) None
    else {
      val rest = id.substring(Prefix.length)
      val colon = rest.indexOf(':')
      val hash = rest.lastIndexOf('#')
      if (colon <= 0 || hash <= colon + 1) None
      else {
        val pos = rest.substring(hash + 1)
        val recordId = rest.substring(colon + 1, hash)
        for {
          source <- SourceType.fromWire(rest.substring(0, colon))
          if pos.nonEmpty && pos.length <= 9 && pos.forall(c => c >= '0' && c <= '9') &&
            pos.charAt(0) != '0' && Shapes.isToken(recordId)
        } yield (source, recordId, pos.toInt)
      }
    }

  def isValid(id: String): Boolean = parse(id).isDefined
}

/** Venue IDs: `openalex:S<digits>` or `sc-venue:<policyVersion>:<hex64>`. */
object VenueId {
  val OpenAlexPrefix = "openalex:"
  val FallbackPrefix = "sc-venue:"
  val FallbackDomainTag = "scholarchain:venue:v1"

  def fromOpenAlex(raw: String): Option[String] =
    OpenAlexId.normalize(raw, OpenAlexEntity.Source).map(OpenAlexPrefix + _)

  /** SHA-256 over `["scholarchain:venue:v1", policyVersion, normalizedVenueName]`. */
  def fromNormalizedName(policyVersion: String, normalizedName: String): Either[String, String] =
    for {
      _ <- Shapes.require(VersionLabel.isValid(policyVersion), "invalid policy version")
      _ <- Shapes.require(normalizedName != null && normalizedName.trim.nonEmpty, "empty name")
    } yield FallbackPrefix + policyVersion + ":" +
      Hashing.digest(FallbackDomainTag, Vector(str(policyVersion), str(normalizedName)))

  def isValid(id: String): Boolean =
    id != null && {
      if (id.startsWith(OpenAlexPrefix))
        OpenAlexId.kindOf(id.substring(OpenAlexPrefix.length)).contains(OpenAlexEntity.Source)
      else Shapes.isVersionedHash(id, FallbackPrefix)
    }
}

/** Institution IDs: `ror:<lowercase ROR suffix>` or `openalex:I<digits>`. */
object InstitutionId {
  val RorPrefix = "ror:"
  val OpenAlexPrefix = "openalex:"

  def fromRor(raw: String): Option[String] = Ror.normalize(raw).map(RorPrefix + _)
  def fromOpenAlex(raw: String): Option[String] =
    OpenAlexId.normalize(raw, OpenAlexEntity.Institution).map(OpenAlexPrefix + _)

  def isValid(id: String): Boolean =
    id != null && {
      if (id.startsWith(RorPrefix)) Ror.isCanonicalBare(id.substring(RorPrefix.length))
      else if (id.startsWith(OpenAlexPrefix))
        OpenAlexId.kindOf(id.substring(OpenAlexPrefix.length)).contains(OpenAlexEntity.Institution)
      else false
    }
}

/** Topic IDs: `openalex:T<digits>`. */
object TopicId {
  val OpenAlexPrefix = "openalex:"

  def fromOpenAlex(raw: String): Option[String] =
    OpenAlexId.normalize(raw, OpenAlexEntity.Topic).map(OpenAlexPrefix + _)

  def isValid(id: String): Boolean =
    id != null && id.startsWith(OpenAlexPrefix) &&
      OpenAlexId.kindOf(id.substring(OpenAlexPrefix.length)).contains(OpenAlexEntity.Topic)
}

/** Dataset snapshot node IDs: `snapshot:<sourceType>/<YYYY-MM-DD>`. */
object DatasetSnapshotId {
  val Prefix = "snapshot:"

  def of(source: SourceType, snapshotDate: String): Either[String, String] =
    Shapes
      .require(SnapshotDate.isValid(snapshotDate), "snapshot must be an ISO date YYYY-MM-DD")
      .map(_ => s"$Prefix${source.wire}/$snapshotDate")

  def isValid(id: String): Boolean =
    id != null && id.startsWith(Prefix) && {
      val rest = id.substring(Prefix.length)
      val slash = rest.indexOf('/')
      slash > 0 && SourceType.fromWire(rest.substring(0, slash)).isDefined &&
      SnapshotDate.isValid(rest.substring(slash + 1))
    }
}

/** Dataset snapshot dates: ISO-8601 calendar dates `YYYY-MM-DD`. */
object SnapshotDate {
  private val Grammar = """[0-9]{4}-[0-9]{2}-[0-9]{2}""".r
  def isValid(s: String): Boolean =
    s != null && Grammar.pattern.matcher(s).matches() &&
      (try { java.time.LocalDate.parse(s); true }
      catch { case _: java.time.format.DateTimeParseException => false })
}

/** Undirected researcher-pair canonicalization (the pair rule). */
object CoauthorPair {

  /**
   * `Some((a, b))` with `a < b` under IdOrdering for two distinct IDs; `None` for a self-pair,
   * which is dropped.
   */
  def canonical(x: String, y: String): Option[(String, String)] = {
    val c = IdOrdering.compare(x, y)
    if (c == 0) None else if (c < 0) Some((x, y)) else Some((y, x))
  }

  /** True when `(a, b)` is already in canonical order (strictly increasing). */
  def isCanonical(a: String, b: String): Boolean = IdOrdering.compare(a, b) < 0
}

/**
 * Coauthor edge IDs: `coauthor-<hex64>`, SHA-256 over `["scholarchain:coauthor-edge:v1",
 * researcherA, researcherB, windowStartYear, windowEndYear, policyVersion]` with
 * `researcherA < researcherB` (the arguments may be given in either order).
 */
object CoauthorEdgeId {
  val Prefix = "coauthor-"
  val DomainTag = "scholarchain:coauthor-edge:v1"

  def of(
      researcherX: String,
      researcherY: String,
      windowStartYear: Int,
      windowEndYear: Int,
      policyVersion: String
  ): Either[String, String] =
    for {
      _ <- Shapes.require(ResearcherId.isValid(researcherX), "malformed researcher ID")
      _ <- Shapes.require(ResearcherId.isValid(researcherY), "malformed researcher ID")
      pair <- CoauthorPair.canonical(researcherX, researcherY).toRight("self-pair")
      _ <- Shapes.require(windowStartYear <= windowEndYear, "window start year > end year")
      _ <- Shapes.require(VersionLabel.isValid(policyVersion), "invalid policy version")
    } yield Prefix + Hashing.digest(
      DomainTag,
      Vector(
        str(pair._1),
        str(pair._2),
        int(windowStartYear.toLong),
        int(windowEndYear.toLong),
        str(policyVersion)
      )
    )

  def isValid(id: String): Boolean = Shapes.isPrefixedHash(id, Prefix)
}

/**
 * Match candidate IDs: `cand-<hex64>`, SHA-256 over `["scholarchain:match-candidate:v1",
 * entityKind, keyA, keyB, blockingPolicyVersion]`, where `keyA < keyB` under IdOrdering (the
 * arguments may be given in either order) and each key is a candidate side key
 * `<id>|<sourceType>|<sourceRecordId>` (see `CandidateRef.key`). The feature policy version is
 * deliberately not part of the identity: re-featurizing the same pair under the same blocking
 * policy keeps the candidate ID.
 */
object MatchCandidateId {
  val Prefix = "cand-"
  val DomainTag = "scholarchain:match-candidate:v1"

  def of(
      entityKind: MatchEntityKind,
      keyX: String,
      keyY: String,
      blockingPolicyVersion: String
  ): Either[String, String] =
    for {
      _ <- Shapes.require(keyX != null && keyX.nonEmpty, "empty candidate key")
      _ <- Shapes.require(keyY != null && keyY.nonEmpty, "empty candidate key")
      pair <- CoauthorPair.canonical(keyX, keyY).toRight("self-pair")
      _ <- Shapes.require(VersionLabel.isValid(blockingPolicyVersion), "invalid policy version")
    } yield Prefix + Hashing.digest(
      DomainTag,
      Vector(str(entityKind.wire), str(pair._1), str(pair._2), str(blockingPolicyVersion))
    )

  def isValid(id: String): Boolean = Shapes.isPrefixedHash(id, Prefix)
}

/**
 * Graph edge IDs: `edge-<hex64>`, SHA-256 over `["scholarchain:graph-edge:v1", edgeType, endpoint1,
 * endpoint2, policyVersion, seq(sourceEvidence)]`. For undirected edge types the endpoints are
 * ordered by IdOrdering; for directed types they are (fromId, toId). Source evidence IDs are
 * deduplicated and sorted.
 */
object GraphEdgeId {
  val Prefix = "edge-"
  val DomainTag = "scholarchain:graph-edge:v1"

  def of(
      edgeType: GraphEdgeType,
      fromId: String,
      toId: String,
      policyVersion: String,
      sourceEvidence: Vector[String]
  ): Either[String, String] =
    for {
      _ <- Shapes.require(Shapes.isToken(fromId) && Shapes.isToken(toId), "malformed endpoint")
      endpoints <-
        if (edgeType.undirected) CoauthorPair.canonical(fromId, toId).toRight("self-loop")
        else Right((fromId, toId))
      _ <- Shapes.require(VersionLabel.isValid(policyVersion), "invalid policy version")
      _ <- Shapes.require(sourceEvidence.nonEmpty, "no source evidence")
      _ <- Shapes.require(sourceEvidence.forall(Shapes.isToken), "malformed source evidence ID")
    } yield Prefix + Hashing.digest(
      DomainTag,
      Vector(
        str(edgeType.wire),
        str(endpoints._1),
        str(endpoints._2),
        str(policyVersion),
        seq(IdOrdering.canonicalSet(sourceEvidence))
      )
    )

  def isValid(id: String): Boolean = Shapes.isPrefixedHash(id, Prefix)
}

/**
 * Chunk and profile IDs: `chunk-<hex64>`, SHA-256 over
 * `["scholarchain:chunk:v1", entityId, sourceVersion, documentType, opt(ordinal), textHash]`.
 * `textHash` is a ContentHash (`sha256:<hex64>`) of the exact chunk text.
 */
object ChunkId {
  val Prefix = "chunk-"
  val DomainTag = "scholarchain:chunk:v1"

  def of(
      entityId: String,
      sourceVersion: String,
      documentType: String,
      ordinal: Option[Int],
      textHash: String
  ): Either[String, String] =
    for {
      _ <- Shapes.require(Shapes.isToken(entityId), "malformed entity ID")
      _ <- Shapes.require(Shapes.isToken(sourceVersion), "malformed source version")
      _ <- Shapes.require(Shapes.isToken(documentType), "malformed document type")
      _ <- Shapes.require(ordinal.forall(_ >= 0), "ordinal must be >= 0")
      _ <- Shapes.require(ContentHash.isValid(textHash), "malformed text hash")
    } yield Prefix + Hashing.digest(
      DomainTag,
      Vector(
        str(entityId),
        str(sourceVersion),
        str(documentType),
        opt(ordinal.map(_.toString)),
        str(textHash)
      )
    )

  def isValid(id: String): Boolean = Shapes.isPrefixedHash(id, Prefix)
}

/**
 * Metric record IDs (the `referenceId` of METRIC_RECORD evidence): `metric-<hex64>`, SHA-256 over
 * `["scholarchain:metric-record:v1", researcherId, windowStartYear, windowEndYear, metricVersion]`.
 * One ID names one researcher's metric record (all measures) for one window under one metric
 * version. The producing run is not part of the ID: the evidence ID adds it, so the same record
 * from two runs yields one metric record ID and two evidence IDs.
 */
object MetricRecordId {
  val Prefix = "metric-"
  val DomainTag = "scholarchain:metric-record:v1"

  def of(
      researcherId: String,
      windowStartYear: Int,
      windowEndYear: Int,
      metricVersion: String
  ): Either[String, String] =
    for {
      _ <- Shapes.require(ResearcherId.isValid(researcherId), "malformed researcher ID")
      _ <- Shapes.require(windowStartYear <= windowEndYear, "window start year > end year")
      _ <- Shapes.require(VersionLabel.isValid(metricVersion), "invalid metric version")
    } yield Prefix + Hashing.digest(
      DomainTag,
      Vector(
        str(researcherId),
        int(windowStartYear.toLong),
        int(windowEndYear.toLong),
        str(metricVersion)
      )
    )

  def isValid(id: String): Boolean = Shapes.isPrefixedHash(id, Prefix)
}

/**
 * Evidence IDs: `ev-<hex64>`, SHA-256 over
 * `["scholarchain:evidence:v1", evidenceType, referenceId, runId]`, where referenceId is the ID of
 * the immutable record the evidence points at (metric record ID, edge ID, chunk ID, path ID, or
 * work ID) and runId is the run that produced that record.
 */
object EvidenceId {
  val Prefix = "ev-"
  val DomainTag = "scholarchain:evidence:v1"

  def of(evidenceType: EvidenceType, referenceId: String, runId: String): Either[String, String] =
    for {
      _ <- Shapes.require(Shapes.isToken(referenceId), "malformed reference ID")
      _ <- Shapes.require(RunId.isValid(runId), "malformed run ID")
    } yield Prefix + Hashing.digest(
      DomainTag,
      Vector(str(evidenceType.wire), str(referenceId), str(runId))
    )

  def isValid(id: String): Boolean = Shapes.isPrefixedHash(id, Prefix)
}

/**
 * Evidence bundle IDs: `bundle-<hex64>`, SHA-256 over
 * `["scholarchain:evidence-bundle:v1", queryId, seq(sorted distinct evidenceIds)]`.
 */
object EvidenceBundleId {
  val Prefix = "bundle-"
  val DomainTag = "scholarchain:evidence-bundle:v1"

  def of(queryId: String, evidenceIds: Vector[String]): Either[String, String] =
    for {
      _ <- Shapes.require(QueryId.isValid(queryId), "malformed query ID")
      _ <- Shapes.require(evidenceIds.forall(EvidenceId.isValid), "malformed evidence ID")
    } yield Prefix + Hashing.digest(
      DomainTag,
      Vector(str(queryId), seq(IdOrdering.canonicalSet(evidenceIds)))
    )

  def isValid(id: String): Boolean = Shapes.isPrefixedHash(id, Prefix)
}

/**
 * Run IDs: `run-<hex64>`, a content address of the immutable run manifest (no wall-clock input),
 * SHA-256 over `["scholarchain:run:v1", pipelineStage, codeVersion, configHash, seq(sorted
 * "<sourceType>/<snapshotDate>"), seq(sorted distinct inputRunIds), seq(parameter keys sorted),
 * seq(parameter values in key order), attempt]`. `attempt` (>= 1) distinguishes deliberate
 * re-executions of an otherwise identical manifest.
 */
object RunId {
  val Prefix = "run-"
  val DomainTag = "scholarchain:run:v1"

  def of(
      pipelineStage: String,
      codeVersion: String,
      configHash: String,
      datasetSnapshots: Vector[(SourceType, String)],
      inputRunIds: Vector[String],
      parameters: Map[String, String],
      attempt: Int
  ): Either[String, String] =
    for {
      _ <- Shapes.require(Shapes.isToken(pipelineStage), "malformed pipeline stage")
      _ <- Shapes.require(GitSha.isValid(codeVersion), "code version must be a 40-hex Git SHA")
      _ <- Shapes.require(ContentHash.isValid(configHash), "malformed config hash")
      _ <- Shapes.require(
        datasetSnapshots.forall(s => SnapshotDate.isValid(s._2)),
        "malformed snapshot date"
      )
      _ <- Shapes.require(inputRunIds.forall(isValid), "malformed input run ID")
      _ <- Shapes.require(parameters.keys.forall(Shapes.isToken), "malformed parameter key")
      _ <- Shapes.require(parameters.values.forall(_ != null), "null parameter value")
      _ <- Shapes.require(attempt >= 1, "attempt must be >= 1")
    } yield {
      val keys = parameters.keys.toVector.sorted(IdOrdering)
      Prefix + Hashing.digest(
        DomainTag,
        Vector(
          str(pipelineStage),
          str(codeVersion),
          str(configHash),
          seq(IdOrdering.canonicalSet(datasetSnapshots.map(s => s"${s._1.wire}/${s._2}"))),
          seq(IdOrdering.canonicalSet(inputRunIds)),
          seq(keys),
          seq(keys.map(parameters)),
          int(attempt.toLong)
        )
      )
    }

  def isValid(id: String): Boolean = Shapes.isPrefixedHash(id, Prefix)
}

/** Runtime query IDs: `qry-` plus 1 to 64 characters of [0-9A-Za-z-] (for example a UUID). */
object QueryId {
  private val Grammar = """qry-[0-9A-Za-z][0-9A-Za-z-]{0,63}""".r
  def isValid(s: String): Boolean = s != null && Grammar.pattern.matcher(s).matches()
  def fromUuid(uuid: java.util.UUID): String = "qry-" + uuid.toString
}

/** Claim IDs, unique within one answer: `claim-` plus 1 to 64 characters of [0-9A-Za-z-]. */
object ClaimId {
  private val Grammar = """claim-[0-9A-Za-z][0-9A-Za-z-]{0,63}""".r
  def isValid(s: String): Boolean = s != null && Grammar.pattern.matcher(s).matches()
}

/**
 * Asynchronous query job IDs: `job-` plus 1 to 64 characters of [0-9A-Za-z-], the first
 * alphanumeric (for example a UUID). Like QueryId, a job ID is minted once by the runtime and is
 * not derived from content or wall-clock time.
 */
object JobId {
  val Prefix = "job-"
  private val Grammar = """job-[0-9A-Za-z][0-9A-Za-z-]{0,63}""".r
  def isValid(s: String): Boolean = s != null && Grammar.pattern.matcher(s).matches()
  def fromUuid(uuid: java.util.UUID): String = Prefix + uuid.toString
}

/**
 * Authenticated principal IDs: 1 to 64 characters of [a-z0-9-], the first alphanumeric (for example
 * `demo-client`). A principal ID names a caller and is safe to log; it is never a credential.
 */
object PrincipalId {
  private val Grammar = """[a-z0-9][a-z0-9-]{0,63}""".r
  def isValid(s: String): Boolean = s != null && Grammar.pattern.matcher(s).matches()
}

/**
 * Idempotency record IDs: `idem-<hex64>`, SHA-256 over `["scholarchain:idempotency:v1",
 * principalId, operation, keyHash]`, where `operation` is the wire string of an
 * [[scholarchain.core.model.IdempotentOperation]] (for example `POST /v1/query`) and `keyHash` is
 * the ContentHash (`sha256:<hex64>`) of the client's Idempotency-Key. The raw key is never an input
 * here and is never stored: two principals using the same key get different records, and the ID
 * reveals neither the key nor the request.
 */
object IdempotencyRecordId {
  val Prefix = "idem-"
  val DomainTag = "scholarchain:idempotency:v1"

  def of(
      principalId: String,
      operation: IdempotentOperation,
      keyHash: String
  ): Either[String, String] =
    for {
      _ <- Shapes.require(PrincipalId.isValid(principalId), "malformed principal ID")
      _ <- Shapes.require(operation != null, "missing operation")
      _ <- Shapes.require(ContentHash.isValid(keyHash), "malformed key hash")
    } yield Prefix + Hashing.digest(
      DomainTag,
      Vector(str(principalId), str(operation.wire), str(keyHash))
    )

  def isValid(id: String): Boolean = Shapes.isPrefixedHash(id, Prefix)
}
