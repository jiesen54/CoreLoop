package com.example.tools

import com.example.data.local.KeystoreCrypto
import com.example.data.local.SearchProviderMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

data class SearchHit(
    val title: String,
    val url: String,
    val snippet: String,
    val source: String
)

/**
 * Keyless-first web search service with optional API-key backends (Tavily / Brave).
 * Default KEYLESS_AUTO chains DuckDuckGo HTML -> DuckDuckGo Lite -> Wikipedia OpenSearch.
 */
class WebSearchService(
    private val client: OkHttpClient = defaultHttpClient()
) {
    suspend fun search(
        query: String,
        mode: SearchProviderMode,
        maxResults: Int = 5,
        encryptedTavilyKey: String = "",
        encryptedBraveKey: String = ""
    ): Result<List<SearchHit>> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return@withContext Result.failure(IllegalArgumentException("搜索词不能为空"))
        val limit = maxResults.coerceIn(1, 10)

        runCatching {
            when (mode) {
                SearchProviderMode.KEYLESS_AUTO -> {
                    val ddg = runCatching { searchDuckDuckGoHtml(cleanQuery, limit) }.getOrDefault(emptyList())
                    if (ddg.isNotEmpty()) return@runCatching ddg
                    val lite = runCatching { searchDuckDuckGoLite(cleanQuery, limit) }.getOrDefault(emptyList())
                    if (lite.isNotEmpty()) return@runCatching lite
                    val wiki = runCatching { searchWikipedia(cleanQuery, limit, "zh") }.getOrDefault(emptyList())
                    if (wiki.isNotEmpty()) return@runCatching wiki
                    searchWikipedia(cleanQuery, limit, "en")
                }

                SearchProviderMode.DUCKDUCKGO_HTML -> {
                    val hits = searchDuckDuckGoHtml(cleanQuery, limit)
                    if (hits.isNotEmpty()) hits else searchDuckDuckGoLite(cleanQuery, limit)
                }

                SearchProviderMode.WIKIPEDIA -> {
                    val zh = searchWikipedia(cleanQuery, limit, "zh")
                    if (zh.isNotEmpty()) zh else searchWikipedia(cleanQuery, limit, "en")
                }

                SearchProviderMode.TAVILY_API -> {
                    val key = KeystoreCrypto.decrypt(encryptedTavilyKey)
                    if (key.isBlank()) error("尚未配置 Tavily API Key，请在「设置 → 联网搜索」填写或切换到免 Key 模式")
                    searchTavily(cleanQuery, key, limit)
                }

                SearchProviderMode.BRAVE_API -> {
                    val key = KeystoreCrypto.decrypt(encryptedBraveKey)
                    if (key.isBlank()) error("尚未配置 Brave API Key，请在「设置 → 联网搜索」填写或切换到免 Key 模式")
                    searchBrave(cleanQuery, key, limit)
                }
            }
        }
    }

    private fun searchDuckDuckGoHtml(query: String, limit: Int): List<SearchHit> {
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val req = Request.Builder()
            .url("https://html.duckduckgo.com/html/?q=$encoded")
            .header("User-Agent", DESKTOP_UA)
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .get()
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("DuckDuckGo HTML HTTP ${resp.code}")
            val html = resp.body?.string().orEmpty()
            val doc = Jsoup.parse(html)
            return doc.select("div.result, div.web-result")
                .take(limit * 2)
                .mapNotNull { el ->
                    val link = el.selectFirst("a.result__a") ?: return@mapNotNull null
                    val title = link.text().trim()
                    val href = extractActualUrl(link.attr("href"))
                    val snippet = el.selectFirst("a.result__snippet, div.result__snippet")?.text()?.trim().orEmpty()
                    if (title.isBlank() || href.isBlank() || !href.startsWith("http")) null
                    else SearchHit(title, href, snippet, "DuckDuckGo")
                }
                .take(limit)
        }
    }

    private fun searchDuckDuckGoLite(query: String, limit: Int): List<SearchHit> {
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val req = Request.Builder()
            .url("https://lite.duckduckgo.com/lite/?q=$encoded")
            .header("User-Agent", DESKTOP_UA)
            .get()
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("DuckDuckGo Lite HTTP ${resp.code}")
            val doc = Jsoup.parse(resp.body?.string().orEmpty())
            val links = doc.select("a.result-link")
            val snippets = doc.select("td.result-snippet")
            val results = mutableListOf<SearchHit>()
            for (i in 0 until links.size) {
                if (results.size >= limit) break
                val title = links[i].text().trim()
                val href = extractActualUrl(links[i].attr("href"))
                val snippet = snippets.getOrNull(i)?.text()?.trim().orEmpty()
                if (title.isNotBlank() && href.startsWith("http")) {
                    results.add(SearchHit(title, href, snippet, "DDG Lite"))
                }
            }
            return results
        }
    }

    private fun searchWikipedia(query: String, limit: Int, lang: String): List<SearchHit> {
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val url = "https://$lang.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encoded&srlimit=$limit&format=json&utf8=1"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "CoreLoopAndroid/1.0")
            .get()
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Wikipedia HTTP ${resp.code}")
            val json = JSONObject(resp.body?.string().orEmpty())
            val arr = json.optJSONObject("query")?.optJSONArray("search") ?: return emptyList()
            val list = mutableListOf<SearchHit>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val title = item.optString("title")
                val snippet = Jsoup.parse(item.optString("snippet")).text()
                val pageUrl = "https://$lang.wikipedia.org/wiki/${URLEncoder.encode(title.replace(" ", "_"), "UTF-8")}"
                list.add(SearchHit(title, pageUrl, snippet, "Wikipedia($lang)"))
            }
            return list
        }
    }

    private fun searchTavily(query: String, apiKey: String, limit: Int): List<SearchHit> {
        val payload = JSONObject()
            .put("api_key", apiKey)
            .put("query", query)
            .put("max_results", limit)
            .put("search_depth", "basic")
        val req = Request.Builder()
            .url("https://api.tavily.com/search")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Tavily HTTP ${resp.code}")
            val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("results") ?: return emptyList()
            val hits = mutableListOf<SearchHit>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                hits.add(
                    SearchHit(
                        title = o.optString("title"),
                        url = o.optString("url"),
                        snippet = o.optString("content").take(320),
                        source = "Tavily"
                    )
                )
            }
            return hits
        }
    }

    private fun searchBrave(query: String, apiKey: String, limit: Int): List<SearchHit> {
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val req = Request.Builder()
            .url("https://api.search.brave.com/res/v1/web/search?q=$encoded&count=$limit")
            .header("X-Subscription-Token", apiKey)
            .header("Accept", "application/json")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Brave HTTP ${resp.code}")
            val arr = JSONObject(resp.body?.string().orEmpty())
                .optJSONObject("web")
                ?.optJSONArray("results") ?: return emptyList()
            val hits = mutableListOf<SearchHit>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                hits.add(
                    SearchHit(
                        title = o.optString("title"),
                        url = o.optString("url"),
                        snippet = o.optString("description").take(320),
                        source = "Brave"
                    )
                )
            }
            return hits
        }
    }

    private fun extractActualUrl(rawHref: String): String {
        val href = rawHref.trim()
        if (href.startsWith("//")) return "https:$href"
        val uddgIndex = href.indexOf("uddg=")
        if (uddgIndex >= 0) {
            val encodedPart = href.substring(uddgIndex + 5).substringBefore("&")
            return runCatching {
                java.net.URLDecoder.decode(encodedPart, StandardCharsets.UTF_8.name())
            }.getOrDefault(href)
        }
        return href
    }

    companion object {
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}
