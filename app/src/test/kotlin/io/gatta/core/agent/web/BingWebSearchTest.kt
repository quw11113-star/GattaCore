package io.gatta.core.agent.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BingWebSearchTest {
    private val endpoint = "https://cn.bing.com/search?q=test"

    @Test fun prefersHeadingUrlAndDeduplicatesTrackingVariants() {
        val text = "x".repeat(160) + " tail"
        val html = """
            <ol id="b_results">
                <li class="b_algo"><a class="tilk" href="https://example.test/">Site</a>
                <a href="https://example.test/article?utm_source=a#heading"><h2>Article</h2></a>
                <div class="b_caption"><p>$text</p></div></li>
                <li class="b_algo"><h2><a href="https://example.test/article?utm_source=b">Duplicate</a></h2></li>
                <li class="b_algo"><h2><a href="https://example.test/another">Another</a></h2></li>
            </ol>
        """.trimIndent()
        val page = BingWebSearch.parse(html, endpoint, 3)
        assertEquals(listOf("Article", "Another"), page.results.map { it.title })
        assertEquals("https://example.test/article?utm_source=a", page.results.first().url)
        assertEquals(160, page.results.first().snippet.length)
        assertTrue("text_limit" in page.limitReasons)
    }

    @Test fun unrecognizedPageIsNotAnEmptySuccess() {
        val error = runCatching { BingWebSearch.parse("<html></html>", endpoint, 3) }.exceptionOrNull()
        assertEquals("SEARCH_PARSE_FAILED", (error as? WebSearchException)?.code)
    }
}
