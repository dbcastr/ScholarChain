package scholarchain.adversarial.hadoop

/**
 * Inputs that repeat the same invalid value inside one source record (code review phase 04, finding
 * 2 and ruling (b)). Before the repair each repetition produced a byte-identical retained
 * RejectRecord; the normalize reducer then dropped the adjacent copies, so the INVALID_IDENTIFIER
 * counters exceeded the reject lines written.
 *
 * The expected paths carry the 0-based ordinal of the repeated element in the source record:
 *   - dblp `ee[i]`: ordinal among all `<ee>` elements of the record (DOI links or not);
 *   - ORCID `works.external-id[k]`: ordinal among all external-id elements of the document;
 *   - ORCID `organization[k]`: ordinal among all organization elements of the document.
 * Each fixture puts a valid or non-checked element at ordinal 0, so an implementation that counts
 * only the failing values, or only DOI-typed values, does not pass by accident.
 */
object RepeatedRejectFixtures {

  val DblpKey = "journals/adv/RP1"
  val BadDoiLink = "https://doi.org/not-a-doi"

  /** ee[0] is a landing page (not a DOI link); ee[1] and ee[2] are the same invalid DOI link. */
  val dblpRecord: String =
    s"""<article key="$DblpKey"><author>Ann Lee</author><author>Bo Chen</author>""" +
      "<title>Repeated Bad Links.</title><year>2020</year><journal>J. Adv.</journal>" +
      "<ee>https://example.org/landing/rp1</ee>" +
      s"<ee>$BadDoiLink</ee><ee>$BadDoiLink</ee></article>"

  val dblpExpected: Vector[(String, String)] =
    Vector(("ee[1]", "INVALID_DOI"), ("ee[2]", "INVALID_DOI"))

  val OrcidId = "0000-0002-1825-0097"

  /**
   * One ORCID summary: organization[0] is Ringgold-disambiguated (not a ROR, not checked);
   * organization[1] (employment) and organization[2] (education) carry the same invalid ROR. Works:
   * one group with an empty group-level external-ids, two work-summaries. external-id[0] is an EID
   * (not a DOI); external-id[1] and external-id[2] are the same invalid DOI, one per work-summary.
   */
  val orcidXml: String =
    s"""<?xml version="1.0" encoding="UTF-8"?>
       |<record:record xmlns:common="http://www.orcid.org/ns/common" xmlns:record="http://www.orcid.org/ns/record" xmlns:person="http://www.orcid.org/ns/person" xmlns:personal-details="http://www.orcid.org/ns/personal-details" xmlns:activities="http://www.orcid.org/ns/activities" xmlns:employment="http://www.orcid.org/ns/employment" xmlns:education="http://www.orcid.org/ns/education" xmlns:work="http://www.orcid.org/ns/work">
       |<common:orcid-identifier><common:path>$OrcidId</common:path></common:orcid-identifier>
       |<person:person><person:name><personal-details:given-names>Josiah</personal-details:given-names>
       |<personal-details:family-name>Carberry</personal-details:family-name></person:name></person:person>
       |<activities:activities-summary>
       |<activities:employments><activities:affiliation-group>
       |<employment:employment-summary><common:organization><common:name>Ringgold Org</common:name>
       |<common:disambiguated-organization><common:disambiguated-organization-identifier>289570</common:disambiguated-organization-identifier>
       |<common:disambiguation-source>RINGGOLD</common:disambiguation-source></common:disambiguated-organization>
       |</common:organization></employment:employment-summary>
       |</activities:affiliation-group><activities:affiliation-group>
       |<employment:employment-summary><common:organization><common:name>Bad Ror Org</common:name>
       |<common:disambiguated-organization><common:disambiguated-organization-identifier>https://ror.org/not-a-ror</common:disambiguated-organization-identifier>
       |<common:disambiguation-source>ROR</common:disambiguation-source></common:disambiguated-organization>
       |</common:organization></employment:employment-summary>
       |</activities:affiliation-group></activities:employments>
       |<activities:educations><activities:affiliation-group>
       |<education:education-summary><common:organization><common:name>Bad Ror Org</common:name>
       |<common:disambiguated-organization><common:disambiguated-organization-identifier>https://ror.org/not-a-ror</common:disambiguated-organization-identifier>
       |<common:disambiguation-source>ROR</common:disambiguation-source></common:disambiguated-organization>
       |</common:organization></education:education-summary>
       |</activities:affiliation-group></activities:educations>
       |<activities:works><activities:group><common:external-ids/>
       |<work:work-summary><common:external-ids>
       |<common:external-id><common:external-id-type>eid</common:external-id-type><common:external-id-value>2-s2.0-0000000001</common:external-id-value>
       |<common:external-id-relationship>self</common:external-id-relationship></common:external-id>
       |<common:external-id><common:external-id-type>doi</common:external-id-type><common:external-id-value>not-a-doi</common:external-id-value>
       |<common:external-id-relationship>self</common:external-id-relationship></common:external-id>
       |</common:external-ids></work:work-summary>
       |<work:work-summary><common:external-ids>
       |<common:external-id><common:external-id-type>doi</common:external-id-type><common:external-id-value>not-a-doi</common:external-id-value>
       |<common:external-id-relationship>self</common:external-id-relationship></common:external-id>
       |</common:external-ids></work:work-summary>
       |</activities:group></activities:works>
       |</activities:activities-summary>
       |</record:record>""".stripMargin

  val orcidExpected: Vector[(String, String)] = Vector(
    ("organization[1]", "INVALID_ROR"),
    ("organization[2]", "INVALID_ROR"),
    ("works.external-id[1]", "INVALID_DOI"),
    ("works.external-id[2]", "INVALID_DOI")
  )
}
