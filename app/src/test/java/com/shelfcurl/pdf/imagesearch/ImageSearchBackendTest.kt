package com.shelfcurl.pdf.imagesearch

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageSearchBackendTest {

    @Test
    fun buildsMedicalCategoryQueryNeverTheBareTerm() {
        // Even "All" carries a medical modality, so ambiguous terms do not
        // fall back to general web pictures.
        val all = ImageSearchBackend.buildEffectiveQuery("tympanic membrane", "all")
        assertTrue(all.contains("\"tympanic membrane\""))
        assertTrue(all.contains("anatomy"))
        assertTrue(ImageSearchBackend.buildEffectiveQuery("tympanic membrane", "anatomy").contains("anatomy"))
        assertTrue(ImageSearchBackend.buildEffectiveQuery("tympanic membrane", "ct").contains("CT"))
        assertTrue(ImageSearchBackend.buildEffectiveQuery("tympanic membrane", "mri").contains("MRI"))
        assertTrue(ImageSearchBackend.buildEffectiveQuery("tympanic membrane", "endoscopy").contains("endoscop"))
        assertEquals("", ImageSearchBackend.buildEffectiveQuery("  ", "all"))
    }

    @Test
    fun configAndEmptySearchValidationMatchServerContract() {
        val cfg = ImageSearchBackend.configResponse()
        assertEquals(200, cfg.statusCode)
        val cfgJson = JsonParser.parseString(cfg.body.toString(Charsets.UTF_8)).asJsonObject
        val providers = cfgJson.getAsJsonObject("providers")
        assertTrue(providers.get("bing").asBoolean)
        assertTrue(providers.get("openverse").asBoolean)
        assertTrue(providers.get("openi").asBoolean)
        assertTrue(providers.get("wikimedia").asBoolean)
        assertTrue(providers.get("medical").asBoolean)
        assertFalse(providers.get("serper").asBoolean)

        val empty = ImageSearchBackend.search("", "1", "auto", emptyMap())
        assertEquals(400, empty.statusCode)
        assertTrue(empty.body.toString(Charsets.UTF_8).contains("Query is required"))

        val tooLong = ImageSearchBackend.search("a".repeat(201), "1", "auto", emptyMap())
        assertEquals(400, tooLong.statusCode)
    }

    @Test
    fun parsesBingIuscTagsEntitiesStyleDimensionsInEitherOrderAndDeduplicates() {
        val html = """
            <div>
              <a class="iusc" style="height:240px;width:320px;" m="{&quot;turl&quot;:&quot;https://tse1.mm.bing.net/t1.jpg&quot;,&quot;murl&quot;:&quot;https://example.org/ear1.jpg&quot;,&quot;t&quot;:&quot;Tympanic &amp; membrane&#39;s anatomy&quot;,&quot;purl&quot;:&quot;https://example.org/page1&quot;,&quot;cid&quot;:&quot;c1&quot;}"></a>
              <a class="iusc" style="width:600px;height:400px;" m="{&quot;turl&quot;:&quot;https://tse1.mm.bing.net/t1_dup.jpg&quot;,&quot;murl&quot;:&quot;https://example.org/ear1.jpg&quot;,&quot;t&quot;:&quot;Duplicate&quot;}"></a>
              <a class="iusc" m="{&quot;turl&quot;:&quot;https://tse1.mm.bing.net/t2.jpg&quot;,&quot;murl&quot;:&quot;https://example.org/ear2.jpg&quot;}"></a>
              <a class="iusc" m="{&quot;turl&quot;:&quot;javascript:alert(1)&quot;,&quot;murl&quot;:&quot;ftp://bad/img.jpg&quot;}"></a>
            </div>
        """.trimIndent()

        val items = ImageSearchBackend.parseBingHtml(html, "tympanic membrane")
        assertEquals(2, items.size)
        assertEquals("c1", items[0].id)
        assertEquals(320, items[0].width)
        assertEquals(240, items[0].height)
        assertEquals("Tympanic & membrane's anatomy", items[0].alt)
        assertEquals("https://example.org/ear1.jpg", items[0].full)
        // Fallback 400x300 when style attribute missing
        assertEquals(400, items[1].width)
        assertEquals(300, items[1].height)
        assertEquals("tympanic membrane", items[1].alt)
    }

    @Test
    fun parsesSerperGoogleCseSerpApiAndOpenversePayloads() {
        val serper = ImageSearchBackend.parseSerperJson(
            """{"images":[{"thumbnailUrl":"https://t.co/1.jpg","imageUrl":"https://i.co/1.jpg","imageWidth":800,"imageHeight":600,"title":"Cochlea","link":"https://src.co/1"}]}""",
            "cochlea"
        )
        assertEquals(1, serper.size)
        assertEquals(800, serper[0].width)

        val cse = ImageSearchBackend.parseGoogleCseJson(
            """{"items":[{"title":"Incus","link":"https://i.co/2.png","image":{"thumbnailLink":"https://t.co/2.png","width":500,"height":500,"contextLink":"https://src.co/2"}}]}""",
            "incus"
        )
        assertEquals(1, cse.size)
        assertEquals("https://t.co/2.png", cse[0].thumb)

        val serpApi = ImageSearchBackend.parseSerpApiJson(
            """{"images_results":[{"title":"Malleus","thumbnail":"https://t.co/3.jpg","original":"https://i.co/3.jpg","original_width":1024,"original_height":768,"link":"https://src.co/3"}]}""",
            "malleus"
        )
        assertEquals(1, serpApi.size)
        assertEquals(1024, serpApi[0].width)

        val openverse = ImageSearchBackend.parseOpenverseJson(
            """{"results":[{"id":"ov-1","title":"Stapes","thumbnail":"https://t.co/4.jpg","url":"https://i.co/4.jpg","width":640,"height":480,"foreign_landing_url":"https://openverse.org/ov-1"}]}""",
            "stapes"
        )
        assertEquals(1, openverse.size)
        assertEquals("ov-1", openverse[0].id)
    }

    @Test
    fun resolvesAutoProviderPriorityCorrectly() {
        val none = ImageSearchBackend.Credentials()
        val withSerper = ImageSearchBackend.Credentials(serperKey = "s1", googleKey = "g1", googleCx = "cx1")
        val withCse = ImageSearchBackend.Credentials(googleKey = "g1", googleCx = "cx1", serpapiKey = "p1")
        val withSerpApi = ImageSearchBackend.Credentials(serpapiKey = "p1")

        assertEquals("bing", ImageSearchBackend.resolveProvider("auto", none))
        assertEquals("serper", ImageSearchBackend.resolveProvider("auto", withSerper))
        assertEquals("google-cse", ImageSearchBackend.resolveProvider("auto", withCse))
        assertEquals("serpapi", ImageSearchBackend.resolveProvider("auto", withSerpApi))
        assertEquals("openverse", ImageSearchBackend.resolveProvider("openverse", withSerper))
    }

    @Test
    fun enforcesSsrfProtectionOnPrivateLoopbackLinkLocalAndMappedIps() {
        assertTrue(ImageSearchBackend.isBlockedIp("127.0.0.1"))
        assertTrue(ImageSearchBackend.isBlockedIp("10.0.0.5"))
        assertTrue(ImageSearchBackend.isBlockedIp("172.16.0.1"))
        assertTrue(ImageSearchBackend.isBlockedIp("192.168.1.6"))
        assertTrue(ImageSearchBackend.isBlockedIp("169.254.169.254"))
        assertTrue(ImageSearchBackend.isBlockedIp("100.64.0.1"))
        assertTrue(ImageSearchBackend.isBlockedIp("::1"))
        assertTrue(ImageSearchBackend.isBlockedIp("fe80::1"))
        assertTrue(ImageSearchBackend.isBlockedIp("fc00::1"))
        assertTrue(ImageSearchBackend.isBlockedIp("::ffff:127.0.0.1"))
        assertFalse(ImageSearchBackend.isBlockedIp("8.8.8.8"))
        assertFalse(ImageSearchBackend.isBlockedIp("151.101.1.69"))

        val localhostBlocked = runCatching {
            ImageSearchBackend.assertSafeUrl("http://localhost:3000/img.png")
        }.exceptionOrNull() as? ImageSearchBackend.ProxyException
        assertEquals(403, localhostBlocked?.statusCode)

        val badScheme = runCatching {
            ImageSearchBackend.assertSafeUrl("file:///etc/passwd")
        }.exceptionOrNull() as? ImageSearchBackend.ProxyException
        assertEquals(400, badScheme?.statusCode)
    }
}
