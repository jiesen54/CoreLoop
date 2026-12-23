package com.example.tools

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import net.ladenthin.llama.callback.ToolHandler
import net.ladenthin.llama.value.ToolDefinition
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class WebSearchHit(
    val title: String,
    val url: String,
    val snippet: String
)

data class FetchedPage(
    val url: String,
    val title: String,
    val description: String,
    val content: String,
    val error: String? = null
)

data class ToolActivityEvent(
    val toolName: String,
    val summary: String
)

/**
 * Keyless web access, crawling, and multi-site digest tools backed by OkHttp + Jsoup.
 * Exposed via net.ladenthin:llama-android native ToolDefinition/ToolHandler API so
 * llama.cpp handles JSON tool calling natively without fragile regex dialect parsers.
 */
class WebToolsService(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
) {
    fun buildToolDefinitions(): List<ToolDefinition> = listOf(
        ToolDefinition(
            TOOL_SEARCH,
            "搜索互联网公开网页，返回标题、链接与摘要。用户要求检索任何主题时直接调用。",
            """{"type":"object","properties":{"query":{"type":"string","description":"搜索关键词"},"limit":{"type":"integer","description":"1到50，默认跟随工作区设置"}},"required":["query"]}"""
        ),
        ToolDefinition(
            TOOL_FETCH,
            "抓取指定 HTTP/HTTPS 网页正文内容。",
            """{"type":"object","properties":{"url":{"type":"string","description":"完整 http/https 网址"},"max_chars":{"type":"integer","description":"默认3200"}},"required":["url"]}"""
        ),
        ToolDefinition(
            TOOL_SUMMARIZE,
            "批量抓取多个网页内容（传入关键词或 urls 列表）用于汇总。",
            """{"type":"object","properties":{"query":{"type":"string","description":"搜索关键词"},"urls":{"type":"array","items":{"type":"string"},"description":"URL 列表"},"max_pages":{"type":"integer","description":"1到10，默认3"}},"required":[]}"""
        )
    )

    fun buildHandlers(
        onActivity: (ToolActivityEvent) -> Unit,
        defaultSearchLimit: Int = 5
    ): Map<String, ToolHandler> = mapOf(
        TOOL_SEARCH to ToolHandler { argsJson ->
            val obj = runCatching { JSONObject(argsJson) }.getOrElse { JSONObject() }
            val query = obj.optString("query").trim()
            val safeDefault = defaultSearchLimit.coerceIn(1, 50)
            val limit = if (obj.has("limit")) obj.optInt("limit", safeDefault).coerceIn(1, 50) else safeDefault
            if (query.isBlank()) return@ToolHandler errorJson("缺少搜索关键词 query")
            onActivity(ToolActivityEvent(TOOL_SEARCH, "正在搜索：$query"))
            val hits = kotlinx.coroutines.runBlocking { search(query, limit) }
            hits.fold(
                onSuccess = { list ->
                    onActivity(ToolActivityEvent(TOOL_SEARCH, "已搜索「$query」（${list.size} 条结果）"))
                    val arr = JSONArray()
                    list.forEach { h ->
                        arr.put(JSONObject().put("title", h.title).put("url", h.url).put("snippet", h.snippet))
                    }
                    JSONObject().put("query", query).put("requested_limit", limit).put("results", arr).toString()
                },
                onFailure = { err ->
                    val msg = err.message ?: "搜索失败（国内网络访问可能需代理）"
                    onActivity(ToolActivityEvent(TOOL_SEARCH, "搜索失败：$msg"))
                    errorJson(msg)
                }
            )
        },
        TOOL_FETCH to ToolHandler { argsJson ->
            val obj = runCatching { JSONObject(argsJson) }.getOrElse { JSONObject() }
            val url = obj.optString("url").trim()
            val maxChars = obj.optInt("max_chars", 3200).coerceIn(800, 8000)
            if (url.isBlank()) return@ToolHandler errorJson("缺少网址 url")
            onActivity(ToolActivityEvent(TOOL_FETCH, "正在读取：${shortHost(url)}"))
            val page = kotlinx.coroutines.runBlocking { fetchPage(url, maxChars) }
            if (page.error != null) {
                onActivity(ToolActivityEvent(TOOL_FETCH, "读取失败：${shortHost(url)}"))
                errorJson(page.error)
            } else {
                onActivity(ToolActivityEvent(TOOL_FETCH, "已读取：${page.title.ifBlank { shortHost(url) }}"))
                JSONObject()
                    .put("url", page.url)
                    .put("title", page.title)
                    .put("description", page.description)
                    .put("content", page.content)
                    .toString()
            }
        },
        TOOL_SUMMARIZE to ToolHandler { argsJson ->
            val obj = runCatching { JSONObject(argsJson) }.getOrElse { JSONObject() }
            val query = obj.optString("query").trim()
            val maxPages = obj.optInt("max_pages", 3).coerceIn(1, 10)
            val urlList = buildList {
                val arr = obj.optJSONArray("urls")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val u = arr.optString(i).trim()
                        if (u.startsWith("http://") || u.startsWith("https://")) add(u)
                    }
                }
            }.distinct().take(maxPages)

            onActivity(
                ToolActivityEvent(
                    TOOL_SUMMARIZE,
                    if (urlList.isNotEmpty()) "正在汇总 ${urlList.size} 个网页…" else "正在搜索并汇总：$query"
                )
            )
            val resultJson = kotlinx.coroutines.runBlocking {
                summarizeWebsites(query, urlList, maxPages)
            }
            onActivity(ToolActivityEvent(TOOL_SUMMARIZE, "已完成网页素材采集"))
            resultJson
        }
    )

    suspend fun search(query: String, limit: Int = 4): Result<List<WebSearchHit>> = withContext(Dispatchers.IO) {
        runCatching {
            val ddg = runCatching { searchDuckDuckGoHtml(query, limit) }.getOrDefault(emptyList())
            if (ddg.isNotEmpty()) return@runCatching ddg
            val bing = runCatching { searchBingHtml(query, limit) }.getOrDefault(emptyList())
            if (bing.isNotEmpty()) return@runCatching bing
            error("未获取到搜索结果，请检查网络连接（访问 DuckDuckGo / Bing 可能受网络环境限制）")
        }
    }

    private fun searchDuckDuckGoHtml(query: String, limit: Int): List<WebSearchHit> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url("https://html.duckduckgo.com/html/?q=$enc")
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .get()
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("DuckDuckGo HTTP ${resp.code}")
            parseDuckDuckGoHtml(readBodyCapped(resp), limit)
        }
    }

    private fun searchBingHtml(query: String, limit: Int): List<WebSearchHit> {
        val enc = URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url("https://www.bing.com/search?q=$enc&count=${limit + 2}")
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .get()
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Bing HTTP ${resp.code}")
            parseBingHtml(readBodyCapped(resp), limit)
        }
    }

    suspend fun fetchPage(url: String, maxChars: Int = 3200): FetchedPage = withContext(Dispatchers.IO) {
        var currentUrl = url.trim()
        try {
            var hops = 0
            while (hops <= MAX_REDIRECTS) {
                val safeErr = validatePublicHttpUrl(currentUrl)
                if (safeErr != null) {
                    return@withContext FetchedPage(currentUrl, "", "", "", error = safeErr)
                }
                val req = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .get()
                    .build()
                val outcome: FetchedPage? = client.newCall(req).execute().use { resp ->
                    if (resp.code in 300..399) {
                        val loc = resp.header("Location")?.trim().orEmpty()
                        if (loc.isBlank()) {
                            return@use FetchedPage(currentUrl, "", "", "", error = "重定向缺少目标地址")
                        }
                        val nextUrl = runCatching { URI(currentUrl).resolve(loc).toString() }.getOrNull()
                            ?: return@use FetchedPage(currentUrl, "", "", "", error = "重定向目标无效：$loc")
                        currentUrl = nextUrl
                        hops++
                        return@use null
                    }
                    if (!resp.isSuccessful) {
                        return@use FetchedPage(currentUrl, "", "", "", error = "网页请求失败 HTTP ${resp.code}")
                    }
                    val contentType = resp.header("Content-Type").orEmpty().lowercase()
                    val rawBody = readBodyCapped(resp)
                    if (contentType.contains("application/json") || contentType.startsWith("text/plain")) {
                        val trimmed = rawBody.trim().take(maxChars)
                        return@use FetchedPage(currentUrl, shortHost(currentUrl), "", trimmed)
                    }
                    extractReadableHtml(resp.request.url.toString(), rawBody, maxChars)
                }
                if (outcome != null) return@withContext outcome
            }
            FetchedPage(currentUrl, "", "", "", error = "重定向次数过多（超过 $MAX_REDIRECTS 次）")
        } catch (t: Throwable) {
            FetchedPage(currentUrl, "", "", "", error = "访问失败：${t.message ?: t::class.java.simpleName}")
        }
    }

    suspend fun summarizeWebsites(
        query: String,
        explicitUrls: List<String>,
        maxPages: Int
    ): String = coroutineScope {
        val urls = if (explicitUrls.isNotEmpty()) {
            explicitUrls.take(maxPages)
        } else {
            if (query.isBlank()) return@coroutineScope errorJson("请提供 query 或 urls 参数")
            val hits = search(query, maxPages).getOrElse { err ->
                return@coroutineScope errorJson(err.message ?: "搜索失败")
            }
            hits.map { it.url }.take(maxPages)
        }
        if (urls.isEmpty()) return@coroutineScope errorJson("未找到可访问的网页")

        val perPageChars = (8000 / urls.size).coerceIn(600, 2600)
        val pages = urls.map { u -> async { fetchPage(u, perPageChars) } }.awaitAll()

        val sources = JSONArray()
        pages.forEach { p ->
            val item = JSONObject().put("url", p.url).put("title", p.title)
            if (p.error != null) item.put("error", p.error)
            else item.put("description", p.description).put("excerpt", p.content)
            sources.put(item)
        }
        JSONObject()
            .put("query", query)
            .put("fetched_count", pages.count { it.error == null })
            .put("sources", sources)
            .toString()
    }

    companion object {
        const val TOOL_SEARCH = "web_search"
        const val TOOL_FETCH = "fetch_webpage"
        const val TOOL_SUMMARIZE = "summarize_websites"

        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"

        private const val MAX_REDIRECTS = 5
        private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024

        private fun readBodyCapped(resp: okhttp3.Response): String {
            val ins = resp.body?.byteStream() ?: return ""
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            ins.use { s ->
                while (out.size() < MAX_RESPONSE_BYTES) {
                    val r = s.read(buf, 0, minOf(buf.size, MAX_RESPONSE_BYTES - out.size()))
                    if (r <= 0) break
                    out.write(buf, 0, r)
                }
            }
            return out.toString(Charsets.UTF_8.name())
        }

        private fun isBlockedAddress(addr: InetAddress): Boolean {
            if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress || addr.isAnyLocalAddress) {
                return true
            }
            val b = addr.address
            if (b.size == 4) {
                val b0 = b[0].toInt() and 0xFF
                val b1 = b[1].toInt() and 0xFF
                // Block CGNAT 100.64.0.0/10 and 0.0.0.0/8
                if (b0 == 0 || (b0 == 100 && b1 in 64..127)) return true
            } else if (b.size == 16) {
                val b0 = b[0].toInt() and 0xFF
                // Block IPv6 Unique Local fc00::/7
                if ((b0 and 0xFE) == 0xFC) return true
            }
            return false
        }

        fun validatePublicHttpUrl(rawUrl: String): String? {
            val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return "网址格式无效：$rawUrl"
            val scheme = uri.scheme?.lowercase().orEmpty()
            if (scheme != "http" && scheme != "https") return "仅支持 http/https 网址"
            val host = uri.host?.lowercase().orEmpty()
            if (host.isBlank()) return "网址缺少主机名"
            if (host == "localhost" || host.endsWith(".local") || host.endsWith(".internal")) {
                return "安全限制：禁止访问本地地址"
            }
            return try {
                val addrs = InetAddress.getAllByName(host)
                if (addrs.isEmpty() || addrs.any(::isBlockedAddress)) {
                    "安全限制：禁止访问内网或本机 IP"
                } else null
            } catch (_: Throwable) {
                "无法解析主机名或网络不可达：$host"
            }
        }

        fun extractReadableHtml(url: String, html: String, maxChars: Int): FetchedPage {
            val doc = Jsoup.parse(html, url)
            val title = doc.title().trim()
            val desc = doc.selectFirst("meta[name=description], meta[property=og:description]")
                ?.attr("content")
                ?.trim()
                .orEmpty()
            doc.select("script, style, noscript, iframe, svg, nav, footer, header, aside, form, button").remove()
            val root = doc.selectFirst("article, main, [role=main], .content, .post-content, .article-content")
                ?: doc.body()
            val text = root?.text()
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                .orEmpty()
                .take(maxChars)
            return FetchedPage(url = url, title = title, description = desc, content = text)
        }

        fun parseDuckDuckGoHtml(html: String, limit: Int): List<WebSearchHit> {
            val doc = Jsoup.parse(html)
            val items = doc.select(".result")
            return buildList {
                for (el in items) {
                    if (size >= limit) break
                    val link = el.selectFirst(".result__a") ?: continue
                    val title = link.text().trim()
                    val rawHref = link.attr("href").trim()
                    val url = unwrapDuckDuckGoRedirect(rawHref)
                    val snippet = el.selectFirst(".result__snippet")?.text()?.trim().orEmpty()
                    if (title.isNotBlank() && (url.startsWith("http://") || url.startsWith("https://"))) {
                        add(WebSearchHit(title, url, snippet))
                    }
                }
            }
        }

        fun parseBingHtml(html: String, limit: Int): List<WebSearchHit> {
            val doc = Jsoup.parse(html)
            val items = doc.select("li.b_algo")
            return buildList {
                for (el in items) {
                    if (size >= limit) break
                    val link = el.selectFirst("h2 a") ?: continue
                    val title = link.text().trim()
                    val url = link.attr("href").trim()
                    val snippet = el.selectFirst(".b_caption p, p")?.text()?.trim().orEmpty()
                    if (title.isNotBlank() && (url.startsWith("http://") || url.startsWith("https://"))) {
                        add(WebSearchHit(title, url, snippet))
                    }
                }
            }
        }

        private fun unwrapDuckDuckGoRedirect(href: String): String {
            if (href.contains("uddg=")) {
                val idx = href.indexOf("uddg=")
                val after = href.substring(idx + 5).substringBefore('&')
                return runCatching { URLDecoder.decode(after, "UTF-8") }.getOrDefault(href)
            }
            return if (href.startsWith("//")) "https:$href" else href
        }

        private fun shortHost(url: String): String =
            runCatching { URI(url).host?.removePrefix("www.") ?: url.take(32) }.getOrDefault(url.take(32))

        private fun errorJson(msg: String): String = JSONObject().put("error", msg).toString()
    }
}
