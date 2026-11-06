package scholarchain.services.auth

import scholarchain.services.ServiceFixtures.*

class ApiKeysSuite extends munit.FunSuite {

  test("a valid bearer key authenticates to its principal and scopes") {
    val p = authenticator.authenticate(Some(s"Bearer $ReaderKey")).toOption.get
    assertEquals(p.id, "test-reader")
    assertEquals(p.scopes, Set(Scope.EvidenceRead))
    assertEquals(
      authenticator.authenticate(Some(s"bearer  $AllKey")).map(_.id),
      Right("test-operator")
    )
  }

  test("missing, malformed, and unknown credentials are distinguished and never echoed") {
    assertEquals(authenticator.authenticate(None), Left(AuthFailure.Missing))
    assertEquals(authenticator.authenticate(Some("   ")), Left(AuthFailure.Missing))
    assertEquals(authenticator.authenticate(Some("Bearer")), Left(AuthFailure.Malformed))
    assertEquals(
      authenticator.authenticate(Some("Bearer " + "a" * 31)),
      Left(AuthFailure.Malformed)
    )
    assertEquals(
      authenticator.authenticate(Some("Bearer " + "a" * 513)),
      Left(AuthFailure.Malformed)
    )
    assertEquals(
      authenticator.authenticate(Some("Bearer " + "a" * 31 + "!")),
      Left(AuthFailure.Malformed)
    )
    assertEquals(authenticator.authenticate(Some("Bearer " + "a" * 40)), Left(AuthFailure.Unknown))
  }

  test("the api-keys-v1 document parses into digests and scopes") {
    val doc =
      s"""{"schemaVersion":"api-keys-v1","keys":[{"principalId":"demo-client","sha256":"${ApiKeys.digestHex(
          AllKey
        )}","scopes":["query:write","evidence:read"]}]}"""
    val entries = ApiKeyDocument.parse(doc).toOption.get
    assertEquals(entries.map(_.principalId), Vector("demo-client"))
    assertEquals(entries.head.scopes, Set(Scope.QueryWrite, Scope.EvidenceRead))
    val auth = ApiKeyAuthenticator.of(entries).toOption.get
    assertEquals(auth.authenticate(Some(s"Bearer $AllKey")).map(_.id), Right("demo-client"))
  }

  test("invalid api-keys-v1 documents are refused without echoing any value") {
    val digest = ApiKeys.digestHex(AllKey)
    val bad = Vector(
      "not json at all SECRETVALUE",
      """{"schemaVersion":"api-keys-v2","keys":[]}""",
      """{"schemaVersion":"api-keys-v1","keys":[]}""",
      s"""{"schemaVersion":"api-keys-v1","keys":[{"principalId":"Demo","sha256":"$digest","scopes":["query:write"]}]}""",
      s"""{"schemaVersion":"api-keys-v1","keys":[{"principalId":"demo","sha256":"$digest","scopes":["admin:all"]}]}""",
      """{"schemaVersion":"api-keys-v1","keys":[{"principalId":"demo","sha256":"SECRETVALUE","scopes":["query:write"]}]}""",
      s"""{"schemaVersion":"api-keys-v1","keys":[{"principalId":"a","sha256":"$digest","scopes":["query:write"]},{"principalId":"b","sha256":"$digest","scopes":["query:write"]}]}""",
      s"""{"schemaVersion":"api-keys-v1","keys":[{"principalId":"demo","sha256":"$digest","scopes":[]}]}""",
      s"""{"schemaVersion":"api-keys-v1","keys":[{"principalId":"demo","sha256":"$digest","scopes":["query:write"],"key":"SECRETVALUE"}]}"""
    )
    bad.foreach { d =>
      val r = ApiKeyDocument.parse(d)
      assert(r.isLeft, d)
      assert(!r.left.toOption.get.contains("SECRETVALUE"), r.toString)
      assert(!r.left.toOption.get.contains(digest), r.toString)
    }
  }
}
