package scholarchain.spark.graph

import scholarchain.core.ids.GraphEdgeId
import scholarchain.core.model.{GraphEdge, GraphEdgeType, GraphNode, GraphNodeType, Provenance}
import scholarchain.core.validation.Validator

/**
 * Builders for the two core graph records. Each one computes the stable ID from the frozen formula
 * in `core`, runs the record's own validator, and returns either the record or the integrity
 * violation that keeps it out of the graph. No record is written without passing its contract.
 */
object Records {

  def node(
      stage: String,
      nodeType: GraphNodeType,
      nodeId: String,
      properties: Map[String, String],
      provenance: Provenance
  ): Either[IntegrityViolation, GraphNode] = {
    val n = GraphNode(GraphNode.SchemaVersion, nodeId, nodeType, properties, provenance)
    val violations = Validator.validate(n)
    if (violations.isEmpty) Right(n)
    else
      Left(
        IntegrityViolation(
          stage,
          IntegrityCode.RecordContractViolation,
          s"node:${nodeType.wire}",
          nodeId,
          violations.map(v => s"${v.path}=${v.code}").distinct.sorted.mkString(","),
          None,
          None
        )
      )
  }

  def edge(
      stage: String,
      edgeType: GraphEdgeType,
      fromId: String,
      toId: String,
      policyVersion: String,
      sourceEvidence: Vector[String],
      properties: Map[String, String],
      provenance: Provenance,
      window: Option[(Int, Int)] = None
  ): Either[IntegrityViolation, GraphEdge] = {
    def fail(detail: String, code: String) =
      IntegrityViolation(
        stage,
        code,
        s"edge:${edgeType.wire}",
        s"$fromId->$toId",
        detail,
        window.map(_._1),
        window.map(_._2)
      )
    GraphEdgeId.of(edgeType, fromId, toId, policyVersion, sourceEvidence) match {
      case Left(err) => Left(fail(err, IntegrityCode.RecordContractViolation))
      case Right(id) =>
        val e = GraphEdge(
          GraphEdge.SchemaVersion,
          id,
          edgeType,
          fromId,
          toId,
          policyVersion,
          Ids.bounded(sourceEvidence, sourceEvidence.size),
          properties,
          provenance
        )
        val violations = Validator.validate(e)
        if (violations.isEmpty) Right(e)
        else
          Left(
            fail(
              violations.map(v => s"${v.path}=${v.code}").distinct.sorted.mkString(","),
              IntegrityCode.RecordContractViolation
            )
          )
    }
  }
}
