package scholarchain.rag.integration

import scholarchain.core.config.{ConfigLoader, ScholarChainConfig}
import scholarchain.rag.embedding.BedrockInvokePort
import scholarchain.rag.workflow.{
  AnswerSynthesisAgent, BedrockConverseModel, BedrockConversePort, ModelRequest, Prompts,
  StructuredCaller, WorkflowClock
}
import scholarchain.storage.aws.{AwsClientSpec, HttpClientBounds}

/**
 * Real-Bedrock answer-synthesis smoke test (opt-in, see [[RagIntegrationProfile]]; `sbt check`
 * never runs it, and it is not run in Phase 9). One Converse call with the versioned
 * `answer-synthesis-v1` system prompt and a tiny graph-evidence block; the reply must pass the
 * `answer-synthesis-output-v1` schema and the typed decoder within the bounded retry policy of the
 * configured `operations.maxWorkflowRetries` (and the workflow deadline) and
 * `ragRuntime.maxClaims`. Model ID: `models.synthesisModel` of the configuration file named by
 * `SCHOLARCHAIN_CONFIG_FILE`; Region and profile: `SCHOLARCHAIN_RAG_IT_REGION`,
 * `SCHOLARCHAIN_RAG_IT_PROFILE`. Cost: one call of about 1,500 input and at most 600 output tokens
 * (the smaller of 600 and `ragRuntime.maxOutputTokens`).
 */
class SynthesisSmokeSuite extends munit.FunSuite {
  import RagIntegrationProfile.*

  test("Bedrock Converse returns schema-valid answer-synthesis output".tag(AwsIntegration)) {
    assume(skipReason.isEmpty, skipReason.getOrElse(""))
    val config = ConfigLoader.load(sys.env).flatMap(ScholarChainConfig.from)
      .fold(es => fail(es.mkString("; ")), identity)
    val http =
      HttpClientBounds.of(4, 2000, 30000, 2000, 60000L, 30000, 20000).fold(e => fail(e), identity)
    val spec = AwsClientSpec.of(env(Region).getOrElse(fail(s"$Region unset")), credentials, http)
      .fold(e => fail(e), identity)
    val client = BedrockInvokePort.client(spec)
    try {
      val model = new BedrockConverseModel(new BedrockConversePort(client))
      val ev = "ev-" + "a" * 64
      val user =
        "<question>{\"text\":\"How many distinct coauthors does the researcher have?\"}</question>\n" +
          "<graph_evidence schema=\"graph-evidence-v2\">\n{\"items\":[{\"evidenceId\":\"" + ev +
          "\",\"evidenceType\":\"METRIC_RECORD\",\"fact\":{\"fact\":\"metric-record-v2\"," +
          "\"researcherId\":\"orcid:0000-0002-1825-0097\",\"window\":{\"startYear\":2015," +
          "\"endYear\":2026},\"distinctCoauthorCount\":3,\"degreeMeasuresComplete\":true," +
          "\"structuralMeasuresComplete\":true}}]}\n</graph_evidence>"
      val request = ModelRequest(
        config.models.synthesisModel,
        Prompts.AnswerSynthesis.id,
        Prompts.AnswerSynthesis.text,
        user,
        math.min(600, config.ragRuntime.maxOutputTokens),
        config.ragRuntime.temperature
      )
      val deadline = System.nanoTime() + config.operations.synchronousDeadlineMs * 1000000L
      val out = new StructuredCaller(model, WorkflowClock.system).call(
        request,
        Prompts.AnswerSynthesisOutputSchema,
        config.operations.maxWorkflowRetries + 1,
        v => AnswerSynthesisAgent.decode(v, config.ragRuntime.maxClaims),
        () => System.nanoTime() > deadline
      ).fold(f => fail(s"${f.reason} after ${f.attempts.size} attempts"), identity)
      println(s"SYNTHESIS SMOKE ${config.models.synthesisModel}: ${out.attempts}")
      assert(out.value.claims.forall(_.evidenceIds.forall(_ == ev)), "only the given evidence ID")
    } finally client.close()
  }
}
