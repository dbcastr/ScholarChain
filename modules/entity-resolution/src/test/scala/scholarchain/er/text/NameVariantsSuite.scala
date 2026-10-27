package scholarchain.er.text

/** Rule `er-name-compat-v1` (Phase 05 review finding 2): both sides of the definition. */
class NameVariantsSuite extends munit.FunSuite {
  private def ok(x: String, y: String): Boolean =
    NameVariants.compatible(PersonName.parse(x), PersonName.parse(y))

  test("the rule is versioned") {
    assertEquals(NameVariants.Version, "er-name-compat-v1")
  }

  test(
    "allowed variants: initials, inverted order, diacritics, middle names, reordering, compounds"
  ) {
    val allowed = Vector(
      "Rune Halvorsk" -> "R. Halvorsk", // initial
      "Rune Halvorsk" -> "Halvorsk, Rune", // Family, Given
      "Rune Halvorsk" -> "Halvorsk, R.", // inverted with initial
      "Rune Halvorsk" -> "Rüne Hälvorsk", // diacritics
      "Rune Halvorsk" -> "RUNE HALVORSK", // case
      "Rune Halvorsk" -> "Rune K. Halvorsk", // extra middle initial
      "J. Peter Halvorsk" -> "Peter Halvorsk", // dropped first initial
      "Jean-Pierre Halvorsk" -> "J.-P. Halvorsk", // hyphenated given name and its initials
      "Wen Zhaolin" -> "Zhaolin Wen", // reordered (family-first order)
      "Wen Zhaolin" -> "Zhaolin W.", // family-first order with an initial
      "Halvorsk Rune" -> "R. Halvorsk", // family-first order against an initial
      "Ada Okonkwo-Lind" -> "Ada Lind", // compound family name
      "Ada Okonkwo Lind" -> "Ada Okonkwo-Lind", // same tokens, hyphen or not
      "Rune Halvorsk 0001" -> "Rune Halvorsk", // dblp homonym suffix is not part of the name
      "Halvorsk" -> "Rune Halvorsk", // no given name on one side
      "" -> "Rune Halvorsk" // no name evidence
    )
    allowed.foreach { case (x, y) =>
      assert(ok(x, y), s"'$x' / '$y' should be compatible")
      assert(ok(y, x), s"'$y' / '$x' should be compatible (symmetry)")
    }
  }

  test("incompatible: different family names, different full given names, unrelated names") {
    val refused = Vector(
      "Maren Rossiter" -> "Wen Zhaolin", // unrelated persons
      "Rune Halvorsk" -> "Rune Berglund", // different family name (also a family-name change)
      "Wen Zhaolin" -> "Wei Zhaolin", // different full given names
      "Robert Halvorsk" -> "Bob Halvorsk", // nicknames are not variants under v1
      "Rune Halvorsk" -> "K. Halvorsk", // initial disagrees
      "Ada Okonkwo" -> "Ada Lind" // disjoint family tokens
    )
    refused.foreach { case (x, y) =>
      assert(!ok(x, y), s"'$x' / '$y' should be incompatible")
      assert(!ok(y, x), s"'$y' / '$x' should be incompatible (symmetry)")
    }
  }

  test("given-name alignment preserves order") {
    assert(ok("R. Kai Halvorsk", "Rune Kai Halvorsk"))
    assert(!ok("K. R. Halvorsk", "Rune Kai Halvorsk"), "initials in the other order")
  }
}
