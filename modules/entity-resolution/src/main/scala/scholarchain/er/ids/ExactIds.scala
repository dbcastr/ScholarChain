package scholarchain.er.ids

import java.util.Locale

import scholarchain.core.ids.{Doi, OpenAlexEntity, OpenAlexId, Orcid, WorkExternalId}
import scholarchain.core.model.WorkRecord

/**
 * Exact identifier rules, policy `er-exact-ids-v1`. Each normalizer returns the canonical form or
 * `None` when the value does not match the identifier's grammar; nothing is guessed. DOI, ORCID,
 * OpenAlex, PubMed, PMC, and MAG delegate to the core normalizers; the remaining schemes (arXiv,
 * Semantic Scholar, repository URL) are matching rules of this module because no selected dataset
 * carries them as a dedicated field yet. They are read from `WorkRecord.externalIds` under the
 * `idType` aliases in [[ExactIds.ExternalAliases]].
 */
object ExactIds {
  val PolicyVersion = "er-exact-ids-v1"

  /** Identifier schemes compared by the work rules. */
  sealed abstract class Scheme(val key: String) extends Product with Serializable
  object Scheme {
    case object Doi extends Scheme("doi")
    case object Arxiv extends Scheme("arxiv")
    case object OpenAlexWork extends Scheme("openalexWork")
    case object S2Paper extends Scheme("s2Paper")
    case object S2Corpus extends Scheme("s2Corpus")
    case object RepositoryUrl extends Scheme("repositoryUrl")
    case object Pmid extends Scheme("pmid")
    case object Pmcid extends Scheme("pmcid")
    case object Mag extends Scheme("mag")
    case object DblpKey extends Scheme("dblpKey")

    /**
     * Schemes whose agreement establishes work identity (tier 1). dblp keys are excluded: dblp
     * itself can hold duplicate records, so a differing key is evidence, not disagreement.
     */
    val authoritative: Vector[Scheme] =
      Vector(Doi, Arxiv, OpenAlexWork, S2Paper, S2Corpus, RepositoryUrl, Pmid, Pmcid, Mag)
  }

  // ---- DOI ----------------------------------------------------------------------------------

  private val DoiLabel = """(?i)^doi\s*:\s*""".r
  private val BareResolver = """(?i)^(dx\.)?doi\.org/""".r

  /**
   * DOI with tolerant prefixes: surrounding whitespace, `doi:` with spaces (`DOI: 10.1/x`), and a
   * scheme-less resolver (`doi.org/10.1/x`) are accepted before the core canonical DOI rule
   * (resolver URLs, percent-decoding, ASCII lowercase).
   */
  def doi(raw: String): Option[String] =
    if (raw == null) None
    else {
      val t = raw.trim
      val unlabeled = DoiLabel.findPrefixOf(t).map(p => t.substring(p.length)).getOrElse(t)
      val withScheme =
        if (BareResolver.findPrefixOf(unlabeled).isDefined) "https://" + unlabeled else unlabeled
      Doi.normalize(withScheme)
    }

  // ---- arXiv --------------------------------------------------------------------------------

  private val ArxivNew = """([0-9]{4}\.[0-9]{4,5})(v[0-9]+)?""".r
  private val ArxivOld = """([a-zA-Z\-]+(\.[a-zA-Z]{2})?/[0-9]{7})(v[0-9]+)?""".r
  private val ArxivPrefixes = Vector(
    "https://arxiv.org/abs/",
    "http://arxiv.org/abs/",
    "https://arxiv.org/pdf/",
    "http://arxiv.org/pdf/",
    "arxiv.org/abs/",
    "arxiv.org/pdf/",
    "arxiv:"
  )
  private val ArxivDoiPrefix = "10.48550/arxiv."

  /**
   * Canonical arXiv identifier without version: `2101.00001` (new style) or `math.GT/0309136` (old
   * style: archive lowercase, subject class uppercase). Accepts `arXiv:` and arxiv.org abs/pdf URLs
   * (with an optional `.pdf`) and the arXiv DOI `10.48550/arXiv.<id>`. The version suffix is
   * dropped: versions of one preprint are one work.
   */
  def arxiv(raw: String): Option[String] =
    if (raw == null) None
    else {
      val t0 = raw.trim
      val lower = t0.toLowerCase(Locale.ROOT)
      val t1 = ArxivPrefixes.find(p => lower.startsWith(p)) match {
        case Some(p) => t0.substring(p.length)
        case None =>
          doi(t0).filter(_.startsWith(ArxivDoiPrefix)).map(_.substring(ArxivDoiPrefix.length))
            .getOrElse(t0)
      }
      val t = if (t1.toLowerCase(Locale.ROOT).endsWith(".pdf")) t1.dropRight(4) else t1
      t match {
        case ArxivNew(id, _) => Some(id)
        case ArxivOld(id, _, _) =>
          val slash = id.indexOf('/')
          val subject = id.substring(0, slash)
          val dot = subject.indexOf('.')
          val canonicalSubject =
            if (dot < 0) subject.toLowerCase(Locale.ROOT)
            else
              subject.substring(0, dot).toLowerCase(Locale.ROOT) + "." +
                subject.substring(dot + 1).toUpperCase(Locale.ROOT)
          Some(canonicalSubject + id.substring(slash))
        case _ => None
      }
    }

  // ---- Semantic Scholar ---------------------------------------------------------------------

  private val S2Sha = """[0-9a-fA-F]{40}""".r
  private val S2Url = """(?i)https?://(www\.)?semanticscholar\.org/paper/(.+/)?([0-9a-f]{40})/?""".r
  private val S2Corpus = """(?i)(corpusid:|corpus_id:)?\s*([1-9][0-9]{0,11})""".r

  /** Semantic Scholar paper ID: 40 hex characters, lowercase; bare or from a paper URL. */
  def s2Paper(raw: String): Option[String] =
    if (raw == null) None
    else
      raw.trim match {
        case S2Sha() => Some(raw.trim.toLowerCase(Locale.ROOT))
        case S2Url(_, _, sha) => Some(sha.toLowerCase(Locale.ROOT))
        case _ => None
      }

  /** Semantic Scholar corpus ID: decimal digits, bare or `CorpusId:<digits>`. */
  def s2Corpus(raw: String): Option[String] =
    if (raw == null) None
    else
      raw.trim match {
        case S2Corpus(_, digits) => Some(digits)
        case _ => None
      }

  // ---- Repository URL -----------------------------------------------------------------------

  private val ScpForm = """git@([A-Za-z0-9.\-]+):(.+)""".r
  private val UrlForm =
    """(?i)(https?|git|ssh)://(git@)?([A-Za-z0-9.\-]+)(:[0-9]+)?(/[^?#]*)?([?#].*)?""".r
  private val ForgeHosts = Set("github.com", "gitlab.com", "bitbucket.org", "codeberg.org")

  /**
   * Stable repository URL: `https://<host>/<path>` with the host lowercased and `www.` removed,
   * query and fragment removed, and a trailing `/` or `.git` removed. On the public forges (GitHub,
   * GitLab, Bitbucket, Codeberg) only `<owner>/<repo>` is kept and lowercased, because those hosts
   * resolve owner and repository names case-insensitively and deeper paths (`/tree/`, `/blob/`)
   * name views of the same repository. `git@host:owner/repo.git` is accepted. Anything without a
   * host and a non-empty path is rejected.
   */
  def repositoryUrl(raw: String): Option[String] =
    if (raw == null) None
    else {
      val t = raw.trim
      val parsed: Option[(String, String)] = t match {
        case ScpForm(host, path) => Some((host, "/" + path))
        case UrlForm(_, _, host, _, path, _) => Some((host, Option(path).getOrElse("")))
        case _ => None
      }
      parsed.flatMap { case (host0, path0) =>
        val host = host0.toLowerCase(Locale.ROOT).stripPrefix("www.")
        val segments0 = path0.split('/').toVector.filter(_.nonEmpty)
        val segments = segments0.lastOption match {
          case Some(last) if last.toLowerCase(Locale.ROOT).endsWith(".git") =>
            segments0.init :+ last.dropRight(4)
          case _ => segments0
        }
        if (host.isEmpty || !host.contains('.') || segments.isEmpty || segments.exists(_.isEmpty))
          None
        else if (ForgeHosts.contains(host)) {
          if (segments.size < 2) None
          else {
            val repo =
              if (segments(1).toLowerCase(Locale.ROOT).endsWith(".git")) segments(1).dropRight(4)
              else segments(1)
            if (repo.isEmpty) None
            else Some(s"https://$host/${segments(0)}/$repo".toLowerCase(Locale.ROOT))
          }
        } else Some(s"https://$host/${segments.mkString("/")}")
      }
    }

  // ---- Researcher identifiers ---------------------------------------------------------------

  def orcid(raw: String): Option[String] = Orcid.normalize(raw)

  def openAlexAuthor(raw: String): Option[String] = OpenAlexId.normalize(raw, OpenAlexEntity.Author)

  def openAlexWork(raw: String): Option[String] = OpenAlexId.normalize(raw, OpenAlexEntity.Work)

  // ---- Work identifier sets -----------------------------------------------------------------

  /** `WorkRecord.externalIds` idType aliases read by this policy. */
  val ExternalAliases: Map[String, Scheme] = Map(
    "arxiv" -> Scheme.Arxiv,
    "s2" -> Scheme.S2Paper,
    "s2paper" -> Scheme.S2Paper,
    "semanticscholar" -> Scheme.S2Paper,
    "corpusid" -> Scheme.S2Corpus,
    "s2corpus" -> Scheme.S2Corpus,
    "repo" -> Scheme.RepositoryUrl,
    "repository" -> Scheme.RepositoryUrl,
    "repourl" -> Scheme.RepositoryUrl,
    "code" -> Scheme.RepositoryUrl,
    WorkExternalId.Pmid -> Scheme.Pmid,
    WorkExternalId.Pmcid -> Scheme.Pmcid,
    WorkExternalId.Mag -> Scheme.Mag
  )

  def normalizeFor(scheme: Scheme, raw: String): Option[String] = scheme match {
    case Scheme.Doi => doi(raw)
    case Scheme.Arxiv => arxiv(raw)
    case Scheme.OpenAlexWork => openAlexWork(raw)
    case Scheme.S2Paper => s2Paper(raw)
    case Scheme.S2Corpus => s2Corpus(raw)
    case Scheme.RepositoryUrl => repositoryUrl(raw)
    case Scheme.Pmid => WorkExternalId.normalize(WorkExternalId.Pmid, raw)
    case Scheme.Pmcid => WorkExternalId.normalize(WorkExternalId.Pmcid, raw)
    case Scheme.Mag => WorkExternalId.normalize(WorkExternalId.Mag, raw)
    case Scheme.DblpKey => Option(raw).map(_.trim).filter(_.nonEmpty)
  }

  /**
   * Every exact identifier of a work, by scheme, as canonical sets. An arXiv DOI also yields the
   * arXiv ID. Values that fail their grammar are dropped here (the Hadoop stage already rejected
   * invalid dedicated fields; an unparsable external ID is simply not evidence).
   */
  def ofWork(w: WorkRecord): Map[Scheme, Set[String]] = {
    val b = scala.collection.mutable.Map.empty[Scheme, Set[String]]
    def add(s: Scheme, v: Option[String]): Unit =
      v.foreach(x => b.update(s, b.getOrElse(s, Set.empty) + x))
    add(Scheme.Doi, w.doi.flatMap(doi))
    add(Scheme.Arxiv, w.doi.flatMap(arxiv))
    add(Scheme.OpenAlexWork, w.openAlexWorkId.flatMap(openAlexWork))
    add(Scheme.DblpKey, w.dblpKey)
    w.externalIds.foreach { e =>
      ExternalAliases.get(e.idType).foreach(s => add(s, normalizeFor(s, e.value)))
    }
    b.toMap
  }

  /** Agreement of one scheme between two identifier sets. */
  sealed abstract class Agreement extends Product with Serializable
  object Agreement {
    case object Equal extends Agreement
    case object Disagree extends Agreement
    case object Absent extends Agreement
  }

  /** Equal when the sets intersect, Disagree when both are non-empty and disjoint. */
  def compare(x: Set[String], y: Set[String]): Agreement =
    if (x.isEmpty || y.isEmpty) Agreement.Absent
    else if ((x intersect y).nonEmpty) Agreement.Equal
    else Agreement.Disagree
}
