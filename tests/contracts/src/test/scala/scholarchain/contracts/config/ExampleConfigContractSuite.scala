package scholarchain.contracts.config

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}

import scholarchain.core.config.{ConfigLoader, ServicesConfig}
import scholarchain.core.model.{SourceSnapshot, SourceType}
import scholarchain.er.policy.MatchPolicy
import scholarchain.rag.workflow.{GraphBinding, WorkflowConfig}
import scholarchain.storage.vectors.VectorIndexCatalog

/**
 * Cross-module contract of the `scholarchain-config-v1` contract example (owned by domain-engineer,
 * read in place): the runtime modules must be composable from it. The rag researcher resolver
 * accepts only candidates whose ER policy equals `entityResolution.policyVersion`, so that value
 * must name the policy entity resolution implements and writes on every decision.
 */
class ExampleConfigContractSuite extends munit.FunSuite {

  private lazy val root: Path = {
    var p = Paths.get(System.getProperty("user.dir")).toAbsolutePath
    while (p != null && !Files.exists(p.resolve("build.sbt"))) p = p.getParent
    p
  }

  private lazy val text = new String(
    Files.readAllBytes(root.resolve(
      "modules/core/src/test/resources/scholarchain/core/config/scholarchain-config-v1.example.yaml"
    )),
    StandardCharsets.UTF_8
  )

  /** Every placeholder of the example gets a dummy value (never a real resource). */
  private lazy val env: Map[String, String] = {
    val names = """\$\{(SCHOLARCHAIN_[A-Z0-9_]+)\}""".r.findAllMatchIn(text).map(_.group(1)).toSet
    names.map { n =>
      n ->
        (n match {
          case x if x.endsWith("_URL") =>
            s"https://sqs.test-region-1.amazonaws.com/000000000000/${x.toLowerCase.replace('_', '-')}"
          case x if x.endsWith("_RUN_ID") => "run-" + (if (x.contains("GRAPH")) "a" else "b") * 64
          case "SCHOLARCHAIN_AWS_ACCOUNT_ID" => "000000000000"
          case "SCHOLARCHAIN_AWS_REGION" => "test-region-1"
          case "SCHOLARCHAIN_NEPTUNE_BULK_LOAD_ROLE_ARN" => "arn:aws:iam::000000000000:role/dummy"
          case x if x.startsWith("SCHOLARCHAIN_HADOOP_") || x == "SCHOLARCHAIN_DBLP_DTD_DIR" =>
            "file:///dummy"
          case x => "dummy-" + x.stripPrefix("SCHOLARCHAIN_").toLowerCase.replace('_', '-')
        })
    }.toMap
  }

  private lazy val config: ServicesConfig =
    ConfigLoader.fromText(text, "example", env).flatMap(ServicesConfig.from)
      .fold(e => fail(e.mkString("; ")), identity)

  test("the example composes the storage vector catalog and the rag workflow configuration") {
    assert(VectorIndexCatalog.from(config.scholarChain.s3Vectors).isRight)
    val binding = GraphBinding.of(
      config.servicesRuntime.binding.graphRunId,
      config.scholarChain.graph.policyVersion,
      config.servicesRuntime.binding.metricVersion,
      Vector(SourceSnapshot(SourceType.Dblp, "2026-10-03"))
    ).fold(e => fail(e), identity)
    assert(WorkflowConfig.from(config.scholarChain, binding).isRight)
  }

  test("entityResolution.policyVersion names the ER policy that entity resolution implements") {
    val configured = config.scholarChain.entityResolution.policyVersion
    val built = MatchPolicy.fromConfig(config.scholarChain.entityResolution)
    assert(
      built.isRight,
      s"the example's entityResolution.policyVersion '$configured' is not an implemented ER policy " +
        s"(MatchPolicy.Known = ${MatchPolicy.Known.mkString(", ")}); rag would refuse every researcher " +
        "candidate of the ER run as 'candidate of another ER policy'"
    )
  }
}
