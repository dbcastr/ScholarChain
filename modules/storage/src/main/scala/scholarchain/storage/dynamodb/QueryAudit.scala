package scholarchain.storage.dynamodb

import scholarchain.core.ids.{ContentHash, QueryId}
import scholarchain.core.model.{AnswerResponse, EvidenceBundle, QueryAuditRecord, QueryPlan}
import scholarchain.storage.common.{Retrier, StorageError}
import scholarchain.storage.dynamodb.AttrValue.S

/** Keys of query audit items in the EvidenceBundle table (access pattern EB4). */
object QueryAuditKeys {

  /**
   * Partition value of a query's audit item. Real bundle IDs start with `bundle-`, so `QA#` can
   * never name an evidence bundle, and a bundle read never sees an audit item.
   */
  def pk(queryId: String): String = s"QA#$queryId"

  val RecordKey = "QUERY_AUDIT"
}

/**
 * The audit record of one runtime query (`core` QueryAuditRecord, `query-audit-v1`), one per query,
 * written once and never expired. It lives in the EvidenceBundle table, the immutable no-TTL audit
 * table, under `bundleId = QA#<queryId>`, `recordKey = QUERY_AUDIT` (access pattern EB4). The item
 * has no `queryId` attribute, so the sparse `byQuery` index keeps listing bundle headers only.
 *
 *   - `put` validates the record with the `core` validator before any request; an invalid record is
 *     INVALID_REQUEST and nothing is written. The write is conditional (`attribute_not_exists`):
 *     the identical record again is `Unchanged`; a different record for the same query is CONFLICT
 *     and the stored record is left untouched (never overwritten).
 *   - `putChecked` additionally runs `QueryAuditRecord.checkAgainst` with the persisted plan,
 *     bundle and answer, and refuses any violation before writing.
 *   - `get` re-verifies the stored payload hash, decodes and validates the record, and checks that
 *     it is the record of the requested query.
 */
final class QueryAuditRepository(store: DynamoStore, retrier: Retrier) {
  private val T = LogicalTable.EvidenceBundle
  val PayloadAttr = "auditJson"

  private def item(r: QueryAuditRecord, json: String): Item.Item =
    Map(
      "bundleId" -> S(QueryAuditKeys.pk(r.queryId)),
      "recordKey" -> S(QueryAuditKeys.RecordKey),
      "auditQueryId" -> S(r.queryId),
      "auditBundleId" -> S(r.evidenceBundleId),
      "auditSchemaVersion" -> S(r.schemaVersion),
      PayloadAttr -> S(json),
      ImmutableWrites.ContentHashAttr -> S(ContentHash.ofText(json))
    )

  def put(record: QueryAuditRecord): Either[StorageError, WriteOutcome] =
    if (record == null) Left(StorageError.Invalid("audit record is null"))
    else Records.encode(record).flatMap(json =>
      ImmutableWrites.put(store, retrier, T, item(record, json))
    )

  /** [[put]] after the cross-record check against what the workflow persisted for the query. */
  def putChecked(
      record: QueryAuditRecord,
      plan: Option[QueryPlan],
      bundle: EvidenceBundle,
      answer: AnswerResponse
  ): Either[StorageError, WriteOutcome] =
    if (record == null || bundle == null || answer == null)
      Left(StorageError.Invalid("audit record, bundle and answer are required"))
    else {
      val vs = QueryAuditRecord.checkAgainst(record, plan, bundle, answer)
      if (vs.nonEmpty)
        Left(
          StorageError.Invalid(vs.map(v => s"${v.path}=${v.code}").distinct.sorted.mkString(","))
        )
      else put(record)
    }

  def get(queryId: String): Either[StorageError, Option[QueryAuditRecord]] =
    if (!QueryId.isValid(queryId)) Left(StorageError.Invalid("malformed query ID"))
    else
      retrier
        .run(_ =>
          store.getItem(
            T,
            Map(
              "bundleId" -> S(QueryAuditKeys.pk(queryId)),
              "recordKey" -> S(QueryAuditKeys.RecordKey)
            )
          )
        )
        .result
        .flatMap {
          case None => Right(None)
          case Some(it) =>
            for {
              json <- Records.verified(it, PayloadAttr)
              r <- Records.decode[QueryAuditRecord](json)
              _ <-
                if (r.queryId == queryId && Item.str(it, "auditQueryId").contains(queryId))
                  Right(())
                else Left(StorageError.Corrupt(s"audit item for $queryId holds query ${r.queryId}"))
            } yield Some(r)
        }
}
