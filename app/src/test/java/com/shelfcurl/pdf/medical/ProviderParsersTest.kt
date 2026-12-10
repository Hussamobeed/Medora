package com.shelfcurl.pdf.medical

import com.shelfcurl.pdf.medical.model.ImageCategory
import com.shelfcurl.pdf.medical.model.MedicalArticleItem
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.network.MedicalHttpClient
import com.shelfcurl.pdf.medical.provider.EuropePmcProvider
import com.shelfcurl.pdf.medical.provider.OpenINlmProvider
import com.shelfcurl.pdf.medical.provider.OpenverseProvider
import com.shelfcurl.pdf.medical.provider.PubMedProvider
import com.shelfcurl.pdf.medical.provider.WikimediaCommonsProvider
import com.shelfcurl.pdf.medical.provider.WikipediaProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderParsersTest {

    @Test
    fun parsesWikipediaSearchAndSummary() {
        val searchJson = """
            {"pages":[{"id":1,"key":"Incus","title":"Incus"},{"id":2,"key":"Middle_ear","title":"Middle ear"}]}
        """.trimIndent()
        val hits = WikipediaProvider.parseSearchKeys(searchJson)
        assertEquals(2, hits.size)
        assertEquals("Incus", hits[0].key)

        val summaryJson = """
            {
              "type": "standard",
              "title": "Incus",
              "description": "Bone of the middle ear",
              "extract": "The incus or anvil is a bone in the middle ear.",
              "thumbnail": {"source": "https://upload.wikimedia.org/incus.png"},
              "content_urls": {"mobile": {"page": "https://en.wikipedia.org/wiki/Incus"}}
            }
        """.trimIndent()
        val def = WikipediaProvider.parseSummaryJson(summaryJson)
        assertNotNull(def)
        assertEquals("Incus", def?.title)
        assertEquals("https://en.wikipedia.org/wiki/Incus", def?.sourceUrl)
    }

    @Test
    fun parsesWikimediaCommonsAndFiltersNonImages() {
        val json = """
            {
              "query": {
                "pages": {
                  "10": {
                    "title": "File:Gray916_Incus.png",
                    "imageinfo": [{
                      "url": "https://upload.wikimedia.org/Gray916.png",
                      "thumburl": "https://upload.wikimedia.org/thumb/Gray916.png",
                      "descriptionurl": "https://commons.wikimedia.org/wiki/File:Gray916_Incus.png",
                      "width": 800,
                      "height": 600,
                      "mime": "image/png",
                      "extmetadata": {
                        "Artist": {"value": "<a href='x'>Henry Vandyke Carter</a>"},
                        "LicenseShortName": {"value": "Public domain"},
                        "ImageDescription": {"value": "Anatomical diagram of the incus bone."},
                        "Categories": {"value": "Anatomy of the ear"}
                      }
                    }]
                  },
                  "11": {
                    "title": "File:Ear.pdf",
                    "imageinfo": [{
                      "url": "https://upload.wikimedia.org/Ear.pdf",
                      "mime": "application/pdf"
                    }]
                  }
                }
              }
            }
        """.trimIndent()

        val images = WikimediaCommonsProvider.parseCommonsJson(json)
        assertEquals(1, images.size)
        val item = images[0]
        assertEquals("Henry Vandyke Carter", item.author)
        assertEquals("Public domain", item.license)
        assertTrue(ImageCategory.ANATOMY in item.categories)
    }

    @Test
    fun parsesOpenverseImagesAndAttribution() {
        val json = """
            {
              "results": [{
                "id": "abc-123",
                "title": "Tympanic membrane otoscopy",
                "url": "https://example.org/tympanic.jpg",
                "thumbnail": "https://example.org/tympanic_thumb.jpg",
                "width": 1024,
                "height": 768,
                "creator": "ENT Atlas",
                "license": "by",
                "license_version": "4.0",
                "source": "wikimedia",
                "foreign_landing_url": "https://example.org/page",
                "tags": [{"name": "otoscopy"}]
              }]
            }
        """.trimIndent()

        val images = OpenverseProvider.parseOpenverseJson(json)
        assertEquals(1, images.size)
        assertEquals("BY 4.0", images[0].license)
        assertTrue(ImageCategory.ENDOSCOPY in images[0].categories)
    }

    @Test
    fun parsesEuropePmcAndRespectsReusableLicenseForFigures() {
        val searchJson = """
            {
              "resultList": {
                "result": [{
                  "pmid": "30085597",
                  "pmcid": "PMC6123456",
                  "doi": "10.1000/ent.1",
                  "title": "Anatomy of the <i>cochleariform process</i>",
                  "authorString": "Sanna M, Russo A",
                  "journalTitle": "Otology & Neurotology",
                  "pubYear": "2020",
                  "abstractText": "Detailed surgical landmarks of the middle ear.",
                  "isOpenAccess": "Y",
                  "license": "cc by"
                }]
              }
            }
        """.trimIndent()

        val articles = EuropePmcProvider.parseSearchJson(searchJson)
        assertEquals(1, articles.size)
        assertTrue(articles[0].isOpenAccess)
        assertEquals("PMC6123456", articles[0].pmcid)

        val xml = """
            <article>
              <body>
                <fig id="F1">
                  <label>Figure 1</label>
                  <caption><p>Endoscopic view of the cochleariform process</p></caption>
                  <graphic href="fig1"/>
                </fig>
              </body>
            </article>
        """.trimIndent()

        val figs = EuropePmcProvider.parseOpenAccessFiguresXml(xml, "PMC6123456", articles[0])
        assertEquals(1, figs.size)
        assertEquals("https://europepmc.org/api/fulltextRepo?pmcId=PMC6123456&type=FILE&fileName=fig1.jpg&mimeType=image%2Fjpeg&version=1", figs[0].fullUrl)

        val restricted = articles[0].copy(license = "All rights reserved")
        assertTrue(EuropePmcProvider.parseOpenAccessFiguresXml(xml, "PMC6123456", restricted).isEmpty())
        assertFalse(EuropePmcProvider.isReusableLicense("All rights reserved"))
    }

    @Test
    fun parsesPubMedEsearchAndEfetchXml() {
        val esearchJson = """{"esearchresult":{"idlist":["30085597","39328867"]}}"""
        val pmids = PubMedProvider.parseEsearchPmids(esearchJson)
        assertEquals(listOf("30085597", "39328867"), pmids)

        val xml = """
            <PubmedArticleSet>
              <PubmedArticle>
                <MedlineCitation>
                  <PMID>30085597</PMID>
                  <Article>
                    <Journal><Title>Laryngoscope</Title><JournalIssue><PubDate><Year>2022</Year></PubDate></JournalIssue></Journal>
                    <ArticleTitle>Prussak's space surgical anatomy</ArticleTitle>
                    <Abstract><AbstractText Label="OBJECTIVE">To define the boundaries of Prussak's space.</AbstractText></Abstract>
                    <AuthorList><Author><LastName>Smith</LastName><Initials>J</Initials></Author></AuthorList>
                  </Article>
                </MedlineCitation>
                <PubmedData><ArticleIdList><ArticleId IdType="doi">10.1002/lary.123</ArticleId></ArticleIdList></PubmedData>
              </PubmedArticle>
            </PubmedArticleSet>
        """.trimIndent()

        val articles = PubMedProvider.parseEfetchXml(xml)
        assertEquals(1, articles.size)
        assertEquals("30085597", articles[0].pmid)
        assertEquals("10.1002/lary.123", articles[0].doi)
        assertEquals(2022, articles[0].year)
        assertTrue(articles[0].abstractText.contains("OBJECTIVE:"))
    }

    @Test
    fun parsesOpenINlmAndRejectsAnimalOnlyResults() {
        val json = """
            {
              "count": 2,
              "list": [
                {
                  "title": "Contralateral ear in cholesteatoma",
                  "authors": "Rosito LPS, Sperling N",
                  "journal_abbr": "Biomed Res Int",
                  "ccLicense": "by",
                  "detailedQueryURL": "/search?img=PMC5841094_fig2",
                  "getArticleFigures": "/search?uid=PMC5841094&req=5",
                  "imgLarge": "/imgs/512/128/5841094/PMC5841094_fig2.png",
                  "imgThumbLarge": "/imgs/137/128/5841094/PMC5841094_fig2.png",
                  "MeSH": {"major": ["Tympanic Membrane/pathology*"], "minor": ["Adult", "Humans"]},
                  "image": {
                    "caption": "Videotoscopy of posterior epitympanic retraction.",
                    "modalityMajor": "mp"
                  }
                },
                {
                  "title": "Rat middle ear ototoxicity",
                  "authors": "Doe J",
                  "journal_abbr": "Hear Res",
                  "imgLarge": "/imgs/512/100/PMC999_rat.png",
                  "MeSH": {"major": ["Hearing Loss"], "minor": ["Rats", "Animals"]},
                  "image": {
                    "caption": "Rat tympanic membrane",
                    "modalityMajor": "ph"
                  }
                }
              ]
            }
        """.trimIndent()

        val images = OpenINlmProvider.parseOpenIJson(json)
        assertEquals(1, images.size)
        assertEquals("https://openi.nlm.nih.gov/imgs/512/128/5841094/PMC5841094_fig2.png", images[0].fullUrl)
        assertEquals("https://pmc.ncbi.nlm.nih.gov/articles/PMC5841094/", images[0].sourceUrl)
        assertTrue(ImageCategory.ENDOSCOPY in images[0].categories)
    }

    @Test(expected = Exception::class)
    fun rejectsXxeDoctypeInXmlParser() {
        val malicious = """<?xml version="1.0"?><!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><root>&xxe;</root>"""
        MedicalHttpClient.parseXmlSafely(malicious)
    }

    @Test
    fun sanitizesHtmlSafely() {
        val raw = "<script>alert(1)</script><p>Chorda &amp; tympani <b>nerve</b></p>"
        assertEquals("Chorda & tympani nerve", MedicalHttpClient.sanitizeHtmlText(raw))
    }

    @Test
    fun handlesMalformedInputsGracefully() {
        assertTrue(WikipediaProvider.parseSearchKeys("{bad").isEmpty())
        assertTrue(WikimediaCommonsProvider.parseCommonsJson("not json").isEmpty())
        assertTrue(OpenverseProvider.parseOpenverseJson("[]").isEmpty())
        assertTrue(EuropePmcProvider.parseSearchJson("").isEmpty())
        assertTrue(PubMedProvider.parseEfetchXml("<broken").isEmpty())
    }
}
