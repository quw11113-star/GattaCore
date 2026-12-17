package io.gatta.core.agent.web

import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

internal object BingWebSearch {
    private val endpoint = checkNotNull("https://cn.bing.com/search".toHttpUrlOrNull())
    private const val maxSnippet = 160
    private const val maxOutput = 6_000
    val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.6",
    )

    fun searchUrl(query: String, count: Int): String {
        // Share the existing query and UTF-8 URL budget validation.
        PublicWebSearch.searchUrl(query, count)
        return endpoint.newBuilder().addQueryParameter("q", query.trim()).build().toString()
    }

    fun parse(html: String, finalUrl: String, count: Int, ensureActive: () -> Unit = {}): SearchPage {
        require(count in 1..10)
        ensureActive()
        if (html.length > PublicWebSearch.MAX_HTML_CHARS) fail("SEARCH_RESPONSE_TOO_LARGE", "搜索页面超过解析大小限制")
        val base = finalUrl.toHttpUrlOrNull()?.takeIf { it.isHttps && isBing(it.host) }
            ?: fail("SEARCH_PARSE_FAILED", "搜索响应未来自预期站点")
        val document = Jsoup.parse(html, finalUrl)
        if (document.selectFirst("#b_captcha, #b_captcha_container, form[action*=captcha]") != null) {
            fail("SEARCH_CHALLENGE", "搜索站点要求人工验证")
        }
        if (document.title().lowercase(Locale.ROOT).startsWith("429 ")) {
            fail("SEARCH_RATE_LIMITED", "搜索站点暂时限制请求")
        }
        val blocks = document.select("li.b_algo")
        val reasons = linkedSetOf<String>()
        if (blocks.size > 100) reasons += "scan_limit"
        val results = mutableListOf<SearchResult>()
        val seen = hashSetOf<String>()
        var skipped = 0
        var chars = 0
        for (block in blocks.take(100)) {
            ensureActive()
            val heading = block.selectFirst("h2")
            val rawTitle = heading?.text().orEmpty()
            val hrefs = listOfNotNull(heading?.selectFirst("a[href]"), heading?.closest("a[href]"), block.selectFirst("a.tilk[href]"))
            val url = hrefs.firstNotNullOfOrNull { anchor ->
                base.resolve(anchor.attr("href"))?.takeIf { target ->
                    target.username.isEmpty() && target.password.isEmpty() &&
                        (!isBing(target.host) || !target.encodedPath.startsWith("/ck/")) &&
                        target.toString().length <= 2_048
                }?.newBuilder()?.fragment(null)?.build()
            }
            if (url == null || rawTitle.isBlank()) { skipped++; reasons += "invalid_result"; continue }
            val key = url.newBuilder().apply {
                url.queryParameterNames.filter { it.lowercase(Locale.ROOT).startsWith("utm_") }
                    .forEach { removeAllQueryParameters(it) }
            }.build().toString()
            if (!seen.add(key)) continue
            if (results.size >= count) { reasons += "result_limit"; break }
            val rawSnippet = block.selectFirst(".b_caption p, p.b_lineclamp3")?.text().orEmpty()
            val title = takeCompleteCharacters(rawTitle, 240)
            val snippet = takeCompleteCharacters(rawSnippet, maxSnippet)
            val cost = title.length + snippet.length + url.toString().length
            if (chars + cost > maxOutput) { reasons += "output_limit"; continue }
            if (title != rawTitle || snippet != rawSnippet) reasons += "text_limit"
            chars += cost
            results += SearchResult(title, url.toString(), snippet)
        }
        if (results.isEmpty() && (blocks.isNotEmpty() || document.selectFirst("#b_results .b_no")?.text().isNullOrBlank())) {
            fail("SEARCH_PARSE_FAILED", "未识别到搜索结果，页面结构可能已变化")
        }
        return SearchPage("bing_html", finalUrl, results, reasons.isNotEmpty(), limitReasons = reasons.toList(), skippedResults = skipped)
    }

    private fun isBing(host: String) = host == "bing.com" || host.endsWith(".bing.com")
    private fun fail(code: String, message: String): Nothing = throw WebSearchException(code, message)
}
