package com.shelfcurl.pdf.medical

import com.google.gson.JsonParser
import com.shelfcurl.pdf.medical.model.MedicalLookupSettings
import com.shelfcurl.pdf.medical.model.ProviderId
import com.shelfcurl.pdf.medical.model.ProviderStatus
import com.shelfcurl.pdf.medical.provider.MedicalSearchRequest
import com.shelfcurl.pdf.medical.provider.MedoraAiProvider
import com.shelfcurl.pdf.medical.search.MarkdownTextFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MedoraAiAndFormatterTest {

    @Test
    fun payloadRaisesMaxTokensAndRequestsPlainTextWithoutMarkdownAsterisks() {
        val req = MedicalSearchRequest(
            normalizedQuery = "tympanic membrane",
            settings = MedicalLookupSettings(searchLanguage = "en", aiIncludePdfContext = true),
            pdfContext = "Pars flaccida forms the superior portion of the tympanic membrane."
        )
        val json = JsonParser.parseString(MedoraAiProvider.payload(req)).asJsonObject
        assertEquals(2048, json.get("max_tokens").asInt)
        val messages = json.getAsJsonArray("messages")
        assertEquals(3, messages.size())
        val systemPrompt = messages[0].asJsonObject.get("content").asString
        assertTrue(systemPrompt.contains("do not use Markdown asterisks", ignoreCase = true))
        assertTrue(systemPrompt.contains("What it looks like"))
        assertTrue(systemPrompt.contains("endoscopy"))
        assertTrue(systemPrompt.contains("Do not confuse with"))
        assertEquals("tympanic membrane", messages[2].asJsonObject.get("content").asString)
    }

    @Test
    fun parsesLongResponsesArrayContentAndLengthFinishReason() {
        val longBody = "Anatomy of the middle ear. ".repeat(400)
        val responseJson = """
            {
              "provider": "medora-gateway",
              "model": "clinical-v1",
              "choices": [
                {
                  "finish_reason": "length",
                  "message": {
                    "content": [
                      {"type": "text", "text": "$longBody"},
                      {"type": "text", "text": "Continued explanation."}
                    ]
                  }
                }
              ],
              "web": {
                "sources": [
                  {"title": "StatPearls Tympanic Membrane", "url": "https://www.ncbi.nlm.nih.gov/books/NBK448117/"},
                  {"title": "Bad", "url": "javascript:alert(1)"}
                ],
                "images": [
                  {"url": "https://example.org/ignored.png", "source": "https://example.org/page"}
                ]
              }
            }
        """.trimIndent()

        val snap = MedoraAiProvider.parse(responseJson, "tympanic membrane")
        assertEquals(ProviderId.MEDORA_AI, snap.provider)
        assertEquals(ProviderStatus.SUCCESS, snap.status)
        assertEquals(1, snap.definitions.size)
        val def = snap.definitions[0]
        assertTrue(def.summary.length > 9000)
        assertTrue(def.summary.contains("Response reached the model's token limit"))
        assertEquals(1, def.referenceLinks?.size)
        assertEquals("https://www.ncbi.nlm.nih.gov/books/NBK448117/", def.referenceLinks?.first()?.url)
    }

    @Test
    fun stripsAsterisksHeadingsAndBackticksIntoCleanReadableText() {
        val markdown = """
            ### Tympanic Membrane
            **Definition:** The *eardrum* separates the **external** and middle ear.
            * **Pars tensa**: taut inferior part with `3` layers
            * **Pars flaccida**: superior recess *Shrapnell's membrane*
            - Clinical note: Unclosed *asterisk check**
        """.trimIndent()

        val plain = MarkdownTextFormatter.toPlainText(markdown)
        assertFalse(plain.contains('*'))
        assertFalse(plain.contains('#'))
        assertFalse(plain.contains('`'))
        assertTrue(plain.contains("Tympanic Membrane"))
        assertTrue(plain.contains("• Pars tensa: taut inferior part with 3 layers"))
        assertTrue(plain.contains("• Clinical note: Unclosed asterisk check"))
    }
}
