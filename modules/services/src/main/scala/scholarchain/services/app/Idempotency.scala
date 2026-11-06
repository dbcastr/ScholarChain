package scholarchain.services.app

import java.time.Instant

import scholarchain.core.ids.ContentHash
import scholarchain.core.model.UtcTimestamp
import scholarchain.services.api.QueryRequest
import scholarchain.storage.common.Clock

/**
 * `Idempotency-Key` handling. The key is 1..128 visible ASCII characters (RFC 9110 field-value
 * practice); only its ContentHash (`keyHash`) ever leaves this object: the key itself is never
 * stored, logged, or echoed in a response or error.
 */
object IdempotencyKeys {
  private val KeyGrammar = """[\x21-\x7e]{1,128}""".r

  def isValid(k: String): Boolean = k != null && KeyGrammar.pattern.matcher(k).matches()

  /** The `keyHash` of a valid key (the `core` IdempotencyRecord field). */
  def keyHash(k: String): String = ContentHash.ofText(k)
}

/**
 * The canonical form of a `POST /v1/query` body (`query-request-canonical-v1`): every field of the
 * decoded request, defaults filled in, in a fixed order, so two bodies that decode to the same
 * request (key order, whitespace, an explicit default) have the same `requestHash`, and any
 * semantic difference (question, mode, any constraint) changes it.
 */
object QueryCanon {
  val Version = "query-request-canonical-v1"

  private def opt[A](o: Option[A])(f: A => ujson.Value): ujson.Value =
    o.map(f).getOrElse(ujson.Null)

  def canonical(r: QueryRequest): ujson.Obj = {
    val c = r.constraints
    ujson.Obj(
      "canon" -> Version,
      "question" -> r.question,
      "mode" -> r.mode.wire,
      "constraints" -> ujson.Obj(
        "window" ->
          opt(c.window)(w => ujson.Obj("startYear" -> w.startYear, "endYear" -> w.endYear)),
        "graphLimit" -> opt(c.graphLimit)(v => ujson.Num(v.toDouble)),
        "vectorLimit" -> opt(c.vectorLimit)(v => ujson.Num(v.toDouble)),
        "maxPathDepth" -> opt(c.maxPathDepth)(v => ujson.Num(v.toDouble)),
        "timeoutMs" -> opt(c.timeoutMs)(v => ujson.Num(v.toDouble))
      )
    )
  }

  /** The `requestHash` of an IdempotencyRecord. */
  def requestHash(r: QueryRequest): String = ContentHash.ofText(ujson.write(canonical(r)))
}

/** UTC timestamps (`core` UtcTimestamp) of service records, from the injected wall clock. */
object Stamps {
  private def instant(clock: Clock): Instant = Instant.ofEpochMilli(clock.nowMillis())

  def now(clock: Clock): String = UtcTimestamp.format(instant(clock))

  /** The timestamp of `epochMillis` (one clock reading used for several decisions). */
  def at(epochMillis: Long): String = UtcTimestamp.format(Instant.ofEpochMilli(epochMillis))

  /** Epoch milliseconds of `ts`; None if unparseable. */
  def millis(ts: String): Option[Long] = UtcTimestamp.parse(ts).map(_.toEpochMilli)

  /** Now, but never before `after`: a wall-clock step back never makes a record go backwards. */
  def notBefore(clock: Clock, after: String): String = {
    val n = instant(clock)
    UtcTimestamp.parse(after).filter(_.isAfter(n)).map(UtcTimestamp.format).getOrElse(
      UtcTimestamp.format(n)
    )
  }

  def plusSeconds(ts: String, seconds: Long): String =
    UtcTimestamp.parse(ts).map(i => UtcTimestamp.format(i.plusSeconds(seconds))).getOrElse(ts)

  /** Milliseconds from `ts` to now (negative when `ts` is in the future); None if unparseable. */
  def ageMs(clock: Clock, ts: String): Option[Long] = millis(ts).map(clock.nowMillis() - _)
}
