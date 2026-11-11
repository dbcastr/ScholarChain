package scholarchain.hadoop.config

import scholarchain.core.config.{ConfigLoader, HadoopConfig}
import scholarchain.core.model.SourceType
import scholarchain.hadoop.TestSupport

class LocalConfigSuite extends munit.FunSuite {
  private val in = TestSupport.localRawZone
  private val out = TestSupport.tempDir("cfg-out")

  private def load(edit: String => String, env: Map[String, String] = TestSupport.env(in, out)) =
    ConfigLoader
      .fromText(edit(TestSupport.read(TestSupport.localConfig)), "test.yaml", env)
      .left
      .map(_.map(_.path))
      .flatMap(doc => HadoopConfig.from(doc).left.map(_.map(_.path)))

  test("the committed local config loads with every value from the file or the environment") {
    val (cfg, hash) = TestSupport.config(in, out)
    assertEquals(cfg.inputRoot, in.toString)
    assertEquals(cfg.outputRoot, out.toString)
    assertEquals(cfg.snapshots(SourceType.Dblp), "2026-10-03")
    assertEquals(cfg.teams.sources, Vector(SourceType.Dblp))
    assertEquals(cfg.partitions.normalize, 4)
    assertEquals(cfg.outputCompressionCodec, None)
    assert(hash.startsWith("sha256:"))
  }

  test("environment-specific roots must be placeholders, and unset variables are errors") {
    assertEquals(
      load(_.replace("\"${SCHOLARCHAIN_HADOOP_OUTPUT_ROOT}\"", "\"/tmp/literal\"")),
      Left(Vector("hadoop.outputRoot"))
    )
    assert(load(identity, TestSupport.env(in, out) - "SCHOLARCHAIN_DBLP_DTD_DIR").isLeft)
  }

  test("missing keys and inconsistent values are reported, never defaulted") {
    assertEquals(
      load(_.replace("    maxBlockSize: 50\n", "")),
      Left(Vector("hadoop.blocking.maxBlockSize"))
    )
    assertEquals(
      load(_.replace("    oversizeSampleMembers: 20\n", "")),
      Left(Vector("hadoop.blocking.oversizeSampleMembers"))
    )
    assert(load(_.replace("oversizeSampleMembers: 20", "oversizeSampleMembers: 51")).isLeft)
    assertEquals(
      load(_.replace("yearStart: 1936", "yearStart: 2030")),
      Left(Vector("hadoop.dblp.yearStart"))
    )
    assertEquals(
      load(_.replace("largeTeamThreshold: 10", "largeTeamThreshold: 1000")),
      Left(Vector("hadoop.teams.largeTeamThreshold"))
    )
    assertEquals(
      load(_.replace("dblp: \"2026-10-03\"", "dblp: \"2026-13-03\"")),
      Left(Vector("hadoop.snapshots.dblp"))
    )
    assertEquals(
      load(_.replace("retainedRecordTypes: [article", "retainedRecordTypes: [novel, article")),
      Left(Vector("hadoop.dblp.retainedRecordTypes"))
    )
  }
}
