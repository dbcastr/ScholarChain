package scholarchain.rag.context

import scholarchain.core.config.RetrievalConfig
import scholarchain.core.ids.IdOrdering
import scholarchain.rag.embedding.{EmbeddingModelVersion, QueryEmbedder}
import scholarchain.rag.text.{ExactMetricGuard, TextNormalization}
import scholarchain.storage.StorageComponents
import scholarchain.storage.common.StorageError
import scholarchain.storage.embedding.{EmbedFailure, SemanticHit}
import scholarchain.storage.vectors.{VectorIndexSpec, VectorQueryFilters}

/** A built block plus every hit that was left out before budgeting, with the reason. */
final case class ContextBuild(block: SemanticContextBlock, excluded: Vector[(String, String)])

/**
 * Builds a [[SemanticContextBlock]] within a token budget.
 *
 *   - Hits are checked ([[SemanticContext.item]]: key bound to the text identity, document equal to
 *     the vector's chunk, index and text hash, valid provenance); failing hits are excluded with a
 *     reason, never silently dropped.
 *   - Duplicates of one vector key keep the closest. Items are taken in selection order: first the
 *     closest valid item of each query (the query's head), in (distance, key) order, then every
 *     other item in (distance, key) order. With a single query this is plain (distance, key) order,
 *     as in v1. With several queries, every requested document group (a resolved researcher's
 *     profile, a named topic's summary, the work-level group, ...) contributes its closest document
 *     before any group contributes a second, so one group of short, close documents cannot crowd
 *     the others out of the budget.
 *   - Items are added in selection order while the encoded block's token estimate stays within the
 *     budget. The first item that does not fit is cut at a code-point boundary to the longest text
 *     that fits, if at least [[MinTruncatedCodePoints]] remain (`textTruncated` = true); it and all
 *     later items are otherwise omitted and listed in `omittedKeys` (first 100, selection order).
 *   - The kept items are written in (distance, key) order, as `semantic-context-v1` requires.
 * Selection rule version: [[SelectionVersion]] (`context-selection-v2`; v1 selected in plain
 * (distance, key) order over all queries).
 */
object SemanticContextBuilder {
  val MinTruncatedCodePoints = 120
  val SelectionVersion = "context-selection-v2"

  /** [[buildByQuery]] with every hit from one query: plain (distance, key) selection. */
  def build(
      hits: Vector[(String, SemanticHit)],
      tokenBudget: Int
  ): Either[String, ContextBuild] =
    buildByQuery(hits.map { case (index, h) => (0, index, h) }, tokenBudget)

  /** Hits as (query ordinal, index name, hit); see the selection order above. */
  def buildByQuery(
      hits: Vector[(Int, String, SemanticHit)],
      tokenBudget: Int
  ): Either[String, ContextBuild] =
    if (tokenBudget < 1) Left("tokenBudget must be >= 1")
    else {
      val checked =
        hits.map { case (q, index, h) => h.key -> SemanticContext.item(index, h).map(q -> _) }
      val excluded = checked.collect { case (k, Left(reason)) => k -> reason }
      val byDistance: Ordering[ContextItem] =
        Ordering.by[ContextItem, (Double, String)](i => (i.distance, i.vectorKey))(
          Ordering.Tuple2(Ordering.Double.TotalOrdering, IdOrdering)
        )
      val distinct = checked
        .collect { case (_, Right(qi)) => qi }
        .groupBy(_._2.vectorKey)
        .values
        .map(_.minBy(_._2)(byDistance))
        .toVector
      val heads = distinct.groupBy(_._1).values.map(_.map(_._2).min(byDistance)).toVector
        .sorted(byDistance)
      val headKeys = heads.map(_.vectorKey).toSet
      val items =
        heads ++
          distinct.map(_._2).filterNot(i => headKeys.contains(i.vectorKey)).sorted(byDistance)

      def block(xs: Vector[ContextItem], omitted: Vector[String]): SemanticContextBlock = {
        val b = SemanticContextBlock(
          SemanticContext.SchemaVersion,
          SemanticContext.Authority,
          tokenBudget,
          0,
          omitted.nonEmpty || xs.exists(_.textTruncated),
          omitted.take(SemanticContext.MaxOmittedKeys),
          xs.sorted(byDistance)
        )
        b.copy(estimatedTokens = SemanticContext.estimate(b))
      }
      def fits(b: SemanticContextBlock): Boolean = b.estimatedTokens <= tokenBudget

      def cut(i: ContextItem, n: Int): ContextItem = {
        val t = TextNormalization.takeCodePoints(i.text, n) + TextNormalization.Ellipsis
        i.copy(
          text = t,
          textTruncated = true,
          containsNumbers = SemanticContext.hasDigit(t),
          metricStatementsDetected = ExactMetricGuard.scan(t).nonEmpty
        )
      }

      var kept = Vector.empty[ContextItem]
      var rest = items
      var done = false
      while (!done && rest.nonEmpty) {
        val next = rest.head
        if (fits(block(kept :+ next, rest.tail.map(_.vectorKey)))) {
          kept = kept :+ next
          rest = rest.tail
        } else {
          // Longest prefix of the text that fits, by binary search on code points.
          val omittedAfter = rest.tail.map(_.vectorKey)
          var lo = 0
          var hi = TextNormalization.codePointLength(next.text)
          while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (fits(block(kept :+ cut(next, mid), omittedAfter))) lo = mid else hi = mid - 1
          }
          if (lo >= MinTruncatedCodePoints) {
            kept = kept :+ cut(next, lo)
            rest = rest.tail
          }
          done = true
        }
      }
      val result = block(kept, rest.map(_.vectorKey))
      if (!fits(result)) Left(s"even an empty context exceeds the token budget $tokenBudget")
      else
        SemanticContext.validate(result) match {
          case Vector() => Right(ContextBuild(result, excluded))
          case errs => Left(errs.mkString("; "))
        }
    }
}

/** One semantic search request: which index, how many neighbours, which typed filters. */
final case class ContextQuery(spec: VectorIndexSpec, topK: Int, filters: VectorQueryFilters)

/** The retrieval of one question: the block, excluded hits, unresolved and malformed vectors. */
final case class ContextRetrieval(
    build: ContextBuild,
    unresolved: Vector[(String, StorageError)],
    malformed: Vector[(String, Vector[(String, String)])]
)

/**
 * The runtime semantic-context read path: normalize the question (`text-normalization-v1`), embed
 * it with the same model as the documents, query each requested index through storage's
 * `semanticRetrieval` (vector query, then the text fetched from ordinary S3 through the metadata's
 * pointer), and build the context within `retrieval.contextTokenBudget`. `topK` per index is
 * bounded by `retrieval.vectorLimit` and by storage's `s3Vectors.maxTopK` check.
 *
 * Every vector query is filtered on `modelVersion` = the query embedder's model version label (the
 * label stored in every vector's metadata), so query vectors of one model are never compared with
 * vectors of another, whatever the index holds.
 */
final class SemanticContextRetriever(
    storage: StorageComponents,
    retrieval: RetrievalConfig,
    embedder: QueryEmbedder
) {

  /**
   * A retriever over a query function of the configured model (`models.embeddingModel`,
   * `models.embeddingProvider`, `s3Vectors.dimension`): the filter label is the configured model
   * version. Throws IllegalArgumentException when the configuration names no supported model.
   */
  def this(
      storage: StorageComponents,
      retrieval: RetrievalConfig,
      embedQuery: String => Either[EmbedFailure, Vector[Float]]
  ) =
    this(
      storage,
      retrieval,
      QueryEmbedder.of(
        EmbeddingModelVersion
          .fromConfig(storage.config.models, storage.config.s3Vectors)
          .fold(e => throw new IllegalArgumentException(e), _.label)
      )(embedQuery)
    )

  /** The model version every query of this retriever is filtered on. */
  def modelVersion: String = embedder.modelVersion

  def retrieve(question: String, queries: Vector[ContextQuery]): Either[String, ContextRetrieval] =
    for {
      q <- TextNormalization.normalize(question)
      _ <- if (q.isEmpty) Left("question is empty") else Right(())
      _ <- queries.find(c => c.topK < 1 || c.topK > retrieval.vectorLimit) match {
        case Some(c) => Left(s"topK ${c.topK} outside 1..${retrieval.vectorLimit}")
        case None => Right(())
      }
      vector <- embedder.embedQuery(q).left.map(f => s"query embedding failed: ${f.message}")
      results <- queries.foldLeft[Either[String, Vector[(
          ContextQuery,
          scholarchain.storage.embedding.SemanticSearchResult
      )]]](
        Right(Vector.empty)
      ) { case (acc, c) =>
        acc.flatMap(rs =>
          storage.semanticRetrieval
            .search(
              c.spec,
              vector,
              c.topK,
              c.filters.copy(modelVersion = Some(embedder.modelVersion))
            )
            .left
            .map(e => s"search of ${c.spec.indexName} failed: $e")
            .map(r => rs :+ (c -> r))
        )
      }
      built <- SemanticContextBuilder.buildByQuery(
        results.zipWithIndex.flatMap { case ((c, r), n) =>
          r.hits.map(h => (n, c.spec.indexName, h))
        },
        retrieval.contextTokenBudget
      )
    } yield ContextRetrieval(
      built,
      results.flatMap(_._2.unresolved),
      results.flatMap(_._2.malformed)
    )
}
