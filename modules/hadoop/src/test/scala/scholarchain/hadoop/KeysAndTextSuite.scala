package scholarchain.hadoop

import java.io.{ByteArrayOutputStream, DataOutputStream}

import org.apache.hadoop.io.Text
import scholarchain.hadoop.features.BlockingKeys
import scholarchain.hadoop.mr.{CompositeKey, GroupComparator, GroupPartitioner, StablePartition}
import scholarchain.hadoop.text.TextNormalization

class KeysAndTextSuite extends munit.FunSuite {

  private def bytes(t: Text): Array[Byte] = {
    val bo = new ByteArrayOutputStream()
    t.write(new DataOutputStream(bo))
    bo.toByteArray
  }

  test("composite keys split into group and sort parts and reject U+0000") {
    val k = CompositeKey.of("work\tdoi:10.1/x", "dblp|a/b|ff")
    assertEquals(CompositeKey.group(k), "work\tdoi:10.1/x")
    assertEquals(CompositeKey.sort(k), "dblp|a/b|ff")
    intercept[IllegalArgumentException](CompositeKey.of("a\u0000b", "c"))
  }

  test("grouping comparator groups by the group part; byte order keeps a group's keys contiguous") {
    val gc = new GroupComparator
    val a1 = bytes(CompositeKey.of("R|wang|w", "mention:a"))
    val a2 = bytes(CompositeKey.of("R|wang|w", "mention:z"))
    val b = bytes(CompositeKey.of("R|wang|wx", "mention:a"))
    assertEquals(gc.compare(a1, 0, a1.length, a2, 0, a2.length), 0)
    assert(gc.compare(a1, 0, a1.length, b, 0, b.length) < 0)
    // Full-key byte order: every key of group "R|wang|w" sorts before group "R|wang|wx".
    val sorted = Vector(
      CompositeKey.of("R|wang|wx", "a"),
      CompositeKey.of("R|wang|w", "zzz"),
      CompositeKey.of("R|wang|w", "a")
    ).sorted(using Ordering.fromLessThan[Text]((x, y) => x.compareTo(y) < 0))
    assertEquals(sorted.map(CompositeKey.group), Vector("R|wang|w", "R|wang|w", "R|wang|wx"))
    assertEquals(sorted.map(CompositeKey.sort).take(2), Vector("a", "zzz"))
  }

  test(
    "stable partition: known answers (SHA-256 first four bytes mod n), independent of sort part"
  ) {
    // Known answers computed independently with Python hashlib:
    //   int.from_bytes(hashlib.sha256(k.encode()).digest()[:4], "big") % n
    assertEquals(StablePartition.of("doi:10.5555/scholarchain-synthetic.0004", 4), 3)
    assertEquals(StablePartition.of("R|varnquist|i", 4), 2)
    assertEquals(StablePartition.of("", 7), 1)
    val p = new GroupPartitioner
    assertEquals(
      p.getPartition(CompositeKey.of("R|varnquist|i", "x"), new Text(""), 4),
      p.getPartition(CompositeKey.of("R|varnquist|i", "y"), new Text(""), 4)
    )
  }

  test(
    "name normalization: marks folded, case folded, dblp homonym suffix removed, punctuation spaced"
  ) {
    assertEquals(TextNormalization.name("Tomasz Qüellen"), "tomasz quellen")
    assertEquals(TextNormalization.name("Ilsa Varnquist 0001"), "ilsa varnquist")
    assertEquals(TextNormalization.homonymSuffix("Ilsa Varnquist 0001"), Some("0001"))
    assertEquals(TextNormalization.homonymSuffix("Ilsa Varnquist"), None)
    assertEquals(TextNormalization.name("Adaeze Okonkwo-Lind"), "adaeze okonkwo-lind")
    assertEquals(TextNormalization.name("Avinash C. Kak"), "avinash c kak")
    assertEquals(TextNormalization.name("Jürgen  Beyerer "), "jurgen beyerer")
    assertEquals(TextNormalization.name("O'Neil, Patrick"), "o'neil patrick")
    assertEquals(TextNormalization.name("2001"), "2001")
    assertEquals(TextNormalization.name(" - "), "")
    assertEquals(TextNormalization.name("王伟"), "王伟")
  }

  test("title normalization: markup text kept, punctuation removed, trailing period dropped") {
    assertEquals(
      TextNormalization.title("Bounded Coauthor Graphs for Temporal Collaboration Analysis."),
      "bounded coauthor graphs for temporal collaboration analysis"
    )
    assertEquals(
      TextNormalization.title("Sub2-Linear Joins Revisited."),
      "sub2 linear joins revisited"
    )
    assertEquals(TextNormalization.title("O-Notation."), "o notation")
    assertEquals(TextNormalization.title("..."), "")
    assertEquals(TextNormalization.title("ＡＢ"), "ab") // NFKD folds full-width letters
  }

  test("researcher blocking keys: both name orders share keys; one-token names get one key") {
    assertEquals(BlockingKeys.researcher("ilsa varnquist"), Vector("R|varnquist|i", "R|ilsa|v"))
    assertEquals(
      BlockingKeys.researcher("varnquist ilsa").toSet,
      BlockingKeys.researcher("ilsa varnquist").toSet
    )
    assertEquals(BlockingKeys.researcher("i varnquist"), Vector("R|varnquist|i", "R|i|v"))
    assertEquals(BlockingKeys.researcher("plato"), Vector("R|plato|"))
    assertEquals(BlockingKeys.researcher(""), Vector.empty)
  }

  test("work blocking keys skip stop words and use the configured token count") {
    assertEquals(BlockingKeys.work("a study of team size", 3), Vector("W|study_team_size"))
    assertEquals(BlockingKeys.work("the of", 3), Vector.empty)
    assertEquals(BlockingKeys.work("mirrors", 3), Vector("W|mirrors"))
  }
}
