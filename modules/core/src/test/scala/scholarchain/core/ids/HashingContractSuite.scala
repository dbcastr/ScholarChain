package scholarchain.core.ids

import java.nio.charset.StandardCharsets

import scholarchain.core.ids.Hashing.{opt, seq, str}

/**
 * Freezes the byte-exact preimage encoding and digest rendering. Expected values come from the
 * independent Python oracle in src/test/resources/scholarchain/core/stable-id-oracle.py.
 */
class HashingContractSuite extends munit.FunSuite {

  private def hex(bytes: Array[Byte]): String = bytes.map(b => f"${b & 0xff}%02x").mkString

  test("preimage encodes length-prefixed UTF-8 fields, sequences as count then elements") {
    val bytes =
      Hashing.preimage(
        "scholarchain:test:v1",
        Vector(str("a"), str(""), seq(Vector("x", "y")), opt(None))
      )
    assertEquals(
      new String(bytes, StandardCharsets.UTF_8),
      "20:scholarchain:test:v11:a0:1:21:x1:y1:0"
    )
    assertEquals(
      hex(bytes),
      "32303a7363686f6c6172636861696e3a746573743a7631313a61303a313a32313a78313a79313a30"
    )
  }

  test("digest is lowercase SHA-256 hex of the preimage (known answer)") {
    assertEquals(
      Hashing.digest(
        "scholarchain:test:v1",
        Vector(str("a"), str(""), seq(Vector("x", "y")), opt(None))
      ),
      "2eb9ffbf8d36f83098cb27c4d46d43faf21607d93695bacc71fafb088e3c5dd5"
    )
  }

  test("length prefix counts UTF-8 bytes, not UTF-16 chars") {
    val bytes = Hashing.preimage("t", Vector(str("ü"), str("😀")))
    assertEquals(new String(bytes, StandardCharsets.UTF_8), "1:t2:ü4:😀")
  }

  test("field boundaries are unambiguous: (ab, c) and (a, bc) differ") {
    assertNotEquals(
      Hashing.digest("t", Vector(str("ab"), str("c"))),
      Hashing.digest("t", Vector(str("a"), str("bc")))
    )
  }

  test("None and Some(\"\") hash differently") {
    assertNotEquals(
      Hashing.digest("t", Vector(opt(None))),
      Hashing.digest("t", Vector(opt(Some(""))))
    )
  }

  test("domain tags separate formulas with identical fields") {
    assertNotEquals(Hashing.digest("t1", Vector(str("x"))), Hashing.digest("t2", Vector(str("x"))))
  }

  test("content hash is sha256: plus hex of the exact UTF-8 text") {
    assertEquals(
      ContentHash.ofText(""),
      "sha256:e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    )
    assertEquals(
      ContentHash.ofText("Example profile text."),
      "sha256:5d9d3c95f34130fd4d19856c034192d856254e6a50fbcd7a743f5d1428217fe6"
    )
    assertNotEquals(
      ContentHash.ofText("Example profile text.\n"),
      ContentHash.ofText("Example profile text.")
    )
  }

  test("content hash validation accepts only sha256: plus 64 lowercase hex") {
    assert(ContentHash.isValid("sha256:" + "a" * 64))
    assert(!ContentHash.isValid("sha256:" + "A" * 64))
    assert(!ContentHash.isValid("sha256:" + "a" * 63))
    assert(!ContentHash.isValid("md5:" + "a" * 64))
    assert(!ContentHash.isValid(null))
  }
}
