package scholarchain.core.config

import Collect.*

/**
 * `ragRuntime`: runtime bounds of the collaboration-analysis workflow (modules/rag). Every key is
 * required; none is defaulted. The section is literal-only: a scalar that contains an environment
 * placeholder (whole or partial) is rejected, and a key outside [[RagRuntimeConfig.Keys]] is an
 * error. Ranges are inclusive:
 *   - `defaultRankingSize` 1..100: ranks returned when the question names no "top N".
 *   - `maxResearcherNames` 1..10, `maxNameLength` 8..200, `maxFilterTermLength` 8..200: planner
 *     extraction bounds.
 *   - `resolverCandidateLimit` 1..50: candidates read per name; `coauthorContextSize` 0..25:
 *     coauthor IDs shown per candidate.
 *   - `maxEdgeEvidenceFetches` 0..50, `maxWorksPerEdge` 1..20, `maxPaths` 1..10.
 *   - `maxGraphEvidenceItems` 1..500, `maxGraphEvidenceTokens` 64..200000: graph evidence budget.
 *   - `semanticTopKPerIndex` 1..100; where `retrieval` is also read (`ScholarChainConfig`) it must
 *     also be `<= retrieval.vectorLimit` (see [[RagRuntimeConfig.checkRetrieval]]).
 *   - `maxInputTokens` 256..1000000, `maxOutputTokens` 64..32768, `maxClaims` 1..50.
 *   - `temperature` a decimal in [0, 1].
 */
final case class RagRuntimeConfig(
    defaultRankingSize: Int,
    maxResearcherNames: Int,
    maxNameLength: Int,
    maxFilterTermLength: Int,
    resolverCandidateLimit: Int,
    coauthorContextSize: Int,
    maxEdgeEvidenceFetches: Int,
    maxWorksPerEdge: Int,
    maxPaths: Int,
    maxGraphEvidenceItems: Int,
    maxGraphEvidenceTokens: Int,
    semanticTopKPerIndex: Int,
    maxInputTokens: Int,
    maxOutputTokens: Int,
    maxClaims: Int,
    temperature: Double
)

object RagRuntimeConfig {
  val Section = "ragRuntime"

  /** One integer key and its inclusive range. */
  final case class IntBound(key: String, min: Int, max: Int)

  /** The integer keys in field order, with their frozen ranges. */
  val IntBounds: Vector[IntBound] = Vector(
    IntBound("defaultRankingSize", 1, 100),
    IntBound("maxResearcherNames", 1, 10),
    IntBound("maxNameLength", 8, 200),
    IntBound("maxFilterTermLength", 8, 200),
    IntBound("resolverCandidateLimit", 1, 50),
    IntBound("coauthorContextSize", 0, 25),
    IntBound("maxEdgeEvidenceFetches", 0, 50),
    IntBound("maxWorksPerEdge", 1, 20),
    IntBound("maxPaths", 1, 10),
    IntBound("maxGraphEvidenceItems", 1, 500),
    IntBound("maxGraphEvidenceTokens", 64, 200000),
    IntBound("semanticTopKPerIndex", 1, 100),
    IntBound("maxInputTokens", 256, 1000000),
    IntBound("maxOutputTokens", 64, 32768),
    IntBound("maxClaims", 1, 50)
  )

  val TemperatureKey = "temperature"

  /** Every allowed key, in field order. */
  val Keys: Vector[String] = IntBounds.map(_.key) :+ TemperatureKey

  def from(doc: ConfigDocument): R[RagRuntimeConfig] =
    doc.lookup(Section) match {
      case Some(_: ConfigValue.Mapping) =>
        val extra = noExtraKeys(doc, Section, Keys)
        val ints = IntBounds.map { b =>
          val path = s"$Section.${b.key}"
          literal(doc, path).flatMap(_ => intInRange(doc, path, b.min, b.max))
        }
        val tPath = s"$Section.$TemperatureKey"
        val temperature = literal(doc, tPath).flatMap(_ => unitInterval(doc, tPath))
        build((extra +: ints :+ temperature): _*) {
          val v = ints.map(get(_))
          RagRuntimeConfig(
            v(0),
            v(1),
            v(2),
            v(3),
            v(4),
            v(5),
            v(6),
            v(7),
            v(8),
            v(9),
            v(10),
            v(11),
            v(12),
            v(13),
            v(14),
            get(temperature)
          )
        }
      // Missing or not a mapping: one error at the section path, not one per key.
      case Some(_) => Left(Vector(ConfigError(Section, "expected a mapping")))
      case None => Left(Vector(ConfigError(Section, "required key is missing")))
    }

  /**
   * Cross-section rule: the vector results requested per index never exceed the retrieval bound,
   * `semanticTopKPerIndex <= retrieval.vectorLimit`. A violation is one error at
   * `ragRuntime.semanticTopKPerIndex`.
   */
  def checkRetrieval(rag: RagRuntimeConfig, retrieval: RetrievalConfig): R[Unit] =
    require(
      rag.semanticTopKPerIndex <= retrieval.vectorLimit,
      s"$Section.semanticTopKPerIndex",
      s"semanticTopKPerIndex must be <= retrieval.vectorLimit (${retrieval.vectorLimit})"
    )
}
