package scholarchain.rag.chunk

import scholarchain.core.model.SourceType
import scholarchain.rag.text.TextNormalization

/** One chunk: its 0-based ordinal, its code-point range in the normalized text, and its text. */
final case class TextChunk(ordinal: Int, startCodePoint: Int, endCodePoint: Int, text: String)

/**
 * A character-budget chunking policy for permitted abstracts and other long source text.
 *
 *   - The text is first normalized (`text-normalization-v1`); offsets are code points of the
 *     normalized text, so a chunk never splits a surrogate pair.
 *   - A chunk holds at most `maxChars` code points. When text remains after it, the chunk ends at
 *     the last sentence end (". ", "! ", "? ") whose position is at least `minChars`; failing that,
 *     at the last space at or after `minChars`; failing that, exactly at `maxChars`.
 *   - The next chunk starts `overlapChars` code points before the previous end, moved forward to
 *     the next word start, and always after the previous start (progress is guaranteed).
 *   - Chunk ordinals are 0, 1, 2, ... in text order; every chunk of a chunked document carries its
 *     ordinal (a one-chunk document has ordinal 0), and the ordinal is part of the `core` ChunkId.
 *   - A document needing more than `maxChunks` chunks is refused, never silently cut.
 *
 * Token budget: the embedding model accepts up to 8,192 tokens or 50,000 characters (Amazon Titan
 * Text Embeddings V2, AWS documentation read 2026-11-02); AWS gives 4.7 characters per token on
 * average for English, so `maxChars` = 1,200 is about 255 tokens, well inside both limits.
 */
final case class ChunkingPolicy private (
    policyVersion: String,
    maxChars: Int,
    minChars: Int,
    overlapChars: Int,
    maxChunks: Int
) {

  /** The chunks of `raw`, or why it is refused. */
  def chunk(raw: String): Either[String, Vector[TextChunk]] =
    TextNormalization.normalize(raw).flatMap { text =>
      if (text.isEmpty) Left("text is empty after normalization")
      else {
        val cps = text.codePoints().toArray
        val n = cps.length
        def str(from: Int, until: Int): String = new String(cps, from, until - from)
        def isSpace(i: Int): Boolean = i >= 0 && i < n && cps(i) == ' '.toInt
        def isSentenceEnd(i: Int): Boolean =
          i >= 0 && i + 1 < n && isSpace(i + 1) &&
            (cps(i) == '.'.toInt || cps(i) == '!'.toInt || cps(i) == '?'.toInt)
        val out = Vector.newBuilder[TextChunk]
        var start = 0
        var ordinal = 0
        var failure: Option[String] = None
        while (start < n && failure.isEmpty) {
          if (ordinal >= maxChunks)
            failure = Some(s"text needs more than $maxChunks chunks of $maxChars code points")
          else {
            val hardEnd = math.min(start + maxChars, n)
            val end =
              if (hardEnd == n) n
              else {
                val lowest = start + minChars
                val sentence = (hardEnd - 1 to lowest by -1).find(isSentenceEnd).map(_ + 1)
                val space = (hardEnd to lowest by -1).find(isSpace)
                sentence.orElse(space).getOrElse(hardEnd)
              }
            val chunkText = str(start, end).trim
            if (chunkText.nonEmpty) {
              out += TextChunk(ordinal, start, end, chunkText)
              ordinal += 1
            }
            if (end >= n) start = n
            else {
              var next = math.max(end - overlapChars, start + 1)
              while (next < end && !(next == 0 || isSpace(next - 1))) next += 1
              while (next < n && isSpace(next)) next += 1
              start = next
            }
          }
        }
        failure.toLeft(out.result())
      }
    }
}

object ChunkingPolicy {

  /** The policy for permitted abstracts (`abstract-chunking-v1`). */
  val AbstractV1: ChunkingPolicy = ChunkingPolicy("abstract-chunking-v1", 1200, 600, 150, 64)

  def of(
      policyVersion: String,
      maxChars: Int,
      minChars: Int,
      overlapChars: Int,
      maxChunks: Int
  ): Either[String, ChunkingPolicy] =
    if (policyVersion == null || !policyVersion.matches("[a-z][a-z0-9]*(-[a-z0-9]+)*-v[1-9][0-9]*"))
      Left("policyVersion must be a version label")
    else if (maxChars < 32 || maxChars > 20000) Left("maxChars must be within 32..20000")
    else if (minChars < 1 || minChars > maxChars) Left("minChars must be within 1..maxChars")
    else if (overlapChars < 0 || overlapChars >= minChars)
      Left("overlapChars must be within 0..minChars-1")
    else if (maxChunks < 1 || maxChunks > 1000) Left("maxChunks must be within 1..1000")
    else Right(ChunkingPolicy(policyVersion, maxChars, minChars, overlapChars, maxChunks))
}

/**
 * Which sources' abstracts may be embedded (`abstract-permission-v1`). Empty in this version: the
 * dataset manifest (datasets/dataset-manifest.yaml, open question DQ-05) leaves the abstract policy
 * to a human decision. Crossref abstracts keep publisher copyright, OpenAlex abstracts are excluded
 * from samples pending that decision, and no abstract text reaches the pipeline. The chunking
 * policy is therefore exercised against fixtures only. Permitting a source is a reviewed code
 * change after the human decision, recorded under a new policy version.
 */
final case class AbstractPermission(policyVersion: String, permittedSources: Set[SourceType]) {
  def permits(source: SourceType): Boolean = permittedSources.contains(source)
}

object AbstractPermission {
  val Current: AbstractPermission = AbstractPermission("abstract-permission-v1", Set.empty)
}
