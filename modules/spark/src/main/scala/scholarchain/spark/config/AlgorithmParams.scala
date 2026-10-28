package scholarchain.spark.config

import scholarchain.core.config.AlgorithmConfig

/**
 * Typed access to the string parameters of a configured graph algorithm (`graph.community`,
 * `graph.bridge`).
 *
 * There is no default for any parameter: a missing or malformed parameter fails the run with a
 * message naming the key, because a graph metric computed with a silently defaulted parameter would
 * be unreproducible from the run manifest.
 */
object AlgorithmParams {

  def int(a: AlgorithmConfig, key: String): Either[String, Int] =
    a.parameters.get(key) match {
      case Some(v) if v.matches("-?[0-9]{1,9}") => Right(v.toInt)
      case Some(_) => Left(s"graph algorithm '${a.name}' parameter '$key' is not an integer")
      case None => Left(s"graph algorithm '${a.name}' is missing parameter '$key'")
    }

  def positiveInt(a: AlgorithmConfig, key: String): Either[String, Int] =
    int(a, key).flatMap(v =>
      if (v >= 1) Right(v) else Left(s"graph algorithm '${a.name}' parameter '$key' must be >= 1")
    )

  def long(a: AlgorithmConfig, key: String): Either[String, Long] =
    a.parameters.get(key) match {
      case Some(v) if v.matches("-?[0-9]{1,18}") => Right(v.toLong)
      case Some(_) => Left(s"graph algorithm '${a.name}' parameter '$key' is not an integer")
      case None => Left(s"graph algorithm '${a.name}' is missing parameter '$key'")
    }

  def boolean(a: AlgorithmConfig, key: String): Either[String, Boolean] =
    a.parameters.get(key) match {
      case Some("true") => Right(true)
      case Some("false") => Right(false)
      case Some(_) => Left(s"graph algorithm '${a.name}' parameter '$key' must be true or false")
      case None => Left(s"graph algorithm '${a.name}' is missing parameter '$key'")
    }

  def string(a: AlgorithmConfig, key: String, allowed: Set[String]): Either[String, String] =
    a.parameters.get(key) match {
      case Some(v) if allowed.contains(v) => Right(v)
      case Some(v) =>
        Left(
          s"graph algorithm '${a.name}' parameter '$key' = '$v' is not one of " +
            allowed.toVector.sorted.mkString(", ")
        )
      case None => Left(s"graph algorithm '${a.name}' is missing parameter '$key'")
    }
}

/** The community method named by `graph.community.name`, with its parameters resolved. */
final case class CommunitySettings(
    name: String,
    version: String,
    maxIterations: Int,
    weighted: Boolean,
    tieBreak: String,
    parameters: Map[String, String]
)

object CommunitySettings {
  val LabelPropagation = "label-propagation"

  /** Accepted spellings of each implemented method, mapped to the canonical name. */
  val Aliases: Map[String, String] =
    Map(LabelPropagation -> LabelPropagation, "labelPropagation" -> LabelPropagation)
  val Known: Set[String] = Aliases.values.toSet
  val TieBreaks: Set[String] = Set(
    scholarchain.spark.algorithms.LabelPropagation.SmallestLabel,
    scholarchain.spark.algorithms.LabelPropagation.CurrentThenSmallestLabel
  )

  def from(a: AlgorithmConfig): Either[String, CommunitySettings] =
    for {
      name <- Aliases
        .get(a.name)
        .toRight(
          s"graph.community.name '${a.name}' is not implemented " +
            s"(known: ${Aliases.keys.toVector.sorted.mkString(", ")})"
        )
      iterations <- AlgorithmParams.positiveInt(a, "maxIterations")
      weighted <- AlgorithmParams.boolean(a, "weighted")
      tieBreak <- AlgorithmParams.string(a, "tieBreak", TieBreaks)
    } yield CommunitySettings(name, a.version, iterations, weighted, tieBreak, a.parameters)
}

/**
 * The bridge measure named by `graph.bridge.name`, with its parameters resolved. Both implemented
 * measures are always computed and written to the `bridges` dataset; `name` selects which one is
 * carried in `ResearcherMetrics.bridgeScore`.
 */
final case class BridgeSettings(
    name: String,
    version: String,
    sampledSources: Int,
    maxDepth: Int,
    seed: Long,
    parameters: Map[String, String]
)

object BridgeSettings {
  val CrossCommunityDegree = "cross-community-degree"
  val ApproximateBetweenness = "approximate-betweenness"

  /** Accepted spellings of each implemented measure, mapped to the canonical name. */
  val Aliases: Map[String, String] = Map(
    CrossCommunityDegree -> CrossCommunityDegree,
    "crossCommunityDegree" -> CrossCommunityDegree,
    ApproximateBetweenness -> ApproximateBetweenness,
    "approxBetweenness" -> ApproximateBetweenness
  )
  val Known: Set[String] = Aliases.values.toSet

  def from(a: AlgorithmConfig): Either[String, BridgeSettings] =
    for {
      name <- Aliases
        .get(a.name)
        .toRight(
          s"graph.bridge.name '${a.name}' is not implemented " +
            s"(known: ${Aliases.keys.toVector.sorted.mkString(", ")})"
        )
      sources <- AlgorithmParams.positiveInt(a, "sampledSources")
      depth <- AlgorithmParams.positiveInt(a, "maxDepth")
      seed <- AlgorithmParams.long(a, "seed")
    } yield BridgeSettings(name, a.version, sources, depth, seed, a.parameters)
}
