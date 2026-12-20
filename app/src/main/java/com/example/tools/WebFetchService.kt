package com.example.tools

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.util.concurrent.TimeUnit

data class FetchedPage(
    val url: String,
    val title: String,
    val cleanText: String,
    val truncated: Boolean,
    val originalCharCount: Int
)

/**
 * Lightweight OkHttp + Jsoup page cleaner for mobile 4B models (like Gemma 4 E4B).
 * Strips scripts, navbars, footers, ads, and boilerplate; enforces context-safe truncation.
 */
class WebFetchService(
    private val client: OkHttpClient = defaultHttpClient()
) {
    suspend fun fetch(rawUrl: String, maxChars: Int = 3600): Result<FetchedPage> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = rawUrl.trim()
                require(url.startsWith("http://") || url.startsWith("https://")) {
                    "仅支持抓取 http/https 链接"
                }
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", MOBILE_UA)
                    .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .get()
                    .build()

                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("抓取失败 HTTP ${resp.code}")
                    val rawBody = resp.body?.string().orEmpty()
                    val contentType = resp.header("Content-Type").orEmpty()

                    val (title, cleaned) = if (contentType.contains("text/plain") || contentType.contains("markdown")) {
                        url to rawBody.replace(Regex("\n{3,}"), "\n\n").trim()
                    } else {
                        extractReadableText(rawBody)
                    }

                    val safeLimit = maxChars.coerceIn(600, 16_000)
                    val truncated = cleaned.length > safeLimit
                    val snippet = if (truncated) {
                        cleaned.take(safeLimit) + "\n\n[...正文已按移动端上下文安全上限截断，原文共 ${cleaned.length} 字符]"
                    } else {
                        cleaned
                    }

                    FetchedPage(
                        url = resp.request.url.toString(),
                        title = title.ifBlank { url },
                        cleanText = snippet,
                        truncated = truncated,
                        originalCharCount = cleaned.length
                    )
                }
            }
        }

    fun extractReadableText(html: String): Pair<String, String> {
        val doc = Jsoup.parse(html)
        val title = doc.title().trim()
        doc.select("script, style, noscript, iframe, svg, nav, footer, aside, form, button, .ad, .ads, .advertisement, .cookie-banner").remove()

        val mainContainer = doc.selectFirst("article, main, [role=main], #content, .post-content, .article-content")
            ?: doc.body()
            ?: doc

        val blocks = mainContainer.select("h1, h2, h3, h4, p, li, pre, blockquote")
        val text = if (blocks.isNotEmpty()) {
            blocks.mapNotNull { el ->
                val t = el.text().trim()
                if (t.length < 4) null
                else when (el.tagName()) {
                    "h1" -> "# $t"
                    "h2" -> "## $t"
                    "h3", "h4" -> "### $t"
                    "li" -> "- $t"
                    "blockquote" -> "> $t"
                    else -> t
                }
            }.distinct().joinToString("\n")
        } else {
            mainContainer.text()
        }

        val normalized = text
            .replace(Regex("[ \t]+"), " ")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
        return title to normalized
    }

    companion object {
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}
