package com.antonslastyon.albioncraft

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Button
import android.view.Gravity
import android.view.View
import android.os.Bundle
import android.Manifest
import android.content.pm.PackageManager
import android.webkit.JavascriptInterface
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var googleSearchWebView: WebView
    private val googleSearchHandler = Handler(Looper.getMainLooper())
    private var activeGoogleSearchRequest = 0
    private var googleSearchAttempt = 0
    private var activeMediaType = "image"
    private var activeAdultSearch = false
    private var activeGifQuery = ""
    private var gifSearchSourceIndex = 0
    private val adultGifSources = listOf("redgifs.com")
    private var adultGifSourceIndex = 0
    private var activeAdultRawQuery = ""
    private var activeAdultRequestId = 0
    private var showingAdultSearchResults = false
    private lateinit var nativeNavigationBar: View
    private lateinit var searchResultsBackButton: Button

    private fun startRedgifsApiSearch(query: String, requestId: Int) {
        Thread {
            try {
                val userAgent = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
                fun getJson(url: String, bearer: String? = null): org.json.JSONObject {
                    val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                    try {
                        c.requestMethod = "GET"
                        c.connectTimeout = 15000
                        c.readTimeout = 20000
                        c.setRequestProperty("User-Agent", userAgent)
                        c.setRequestProperty("Accept", "application/json")
                        c.setRequestProperty("Referer", "https://www.redgifs.com/")
                        if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer)
                        val code = c.responseCode
                        val stream = if (code in 200..299) c.inputStream else c.errorStream
                        val body = stream.bufferedReader().use { it.readText() }
                        if (code !in 200..299) throw IllegalStateException("RedGIFs HTTP " + code + ": " + body.take(180))
                        return org.json.JSONObject(body)
                    } finally { c.disconnect() }
                }
                val token = getJson("https://api.redgifs.com/v2/auth/temporary").optString("token")
                if (token.isBlank()) throw IllegalStateException("Temporary token missing")

                if (query == "LATEST_GIF") {
                    val result = getJson("https://api.redgifs.com/v2/gifs/search?type=g&order=latest&count=40&page=1", token)
                    val gifs = result.optJSONArray("gifs") ?: org.json.JSONArray()
                    val urls = org.json.JSONArray()
                    val seen = hashSetOf<String>()
                    for (i in 0 until gifs.length()) {
                        val media = gifs.optJSONObject(i)?.optJSONObject("urls") ?: continue
                        val url = media.optString("hd").ifBlank { media.optString("sd") }
                        if (url.startsWith("https://") && seen.add(url)) urls.put(url)
                    }
                    if (urls.length() == 0) throw IllegalStateException("No latest GIFs returned by RedGIFs")
                    runOnUiThread {
                        if (requestId == activeGoogleSearchRequest) {
                            sendGoogleImageCandidates(urls.toString(), requestId)
                            if (::webView.isInitialized) {
                                val msg = org.json.JSONObject.quote("Latest RedGIFs uploads · " + urls.length() + " GIFs")
                                webView.evaluateJavascript("document.getElementById('adultStatus') && (document.getElementById('adultStatus').textContent=" + msg + ")", null)
                            }
                        }
                    }
                    return@Thread
                }

                // Random tag mode: select a real tag from RedGIFs' complete tag catalogue.
                if (query == "RANDOM_TAG") {
                    val catalogue = getJson("https://api.redgifs.com/v1/tags", token)
                        .optJSONArray("tags") ?: org.json.JSONArray()
                    val available = (0 until catalogue.length()).mapNotNull { i ->
                        val item = catalogue.optJSONObject(i) ?: return@mapNotNull null
                        val name = item.optString("name").trim()
                        val count = item.optInt("count", 0)
                        if (name.isNotBlank() && count > 0) Pair(name, count) else null
                    }
                    if (available.isEmpty()) throw IllegalStateException("RedGIFs returned an empty tag catalogue")
                    val chosen = available[java.util.concurrent.ThreadLocalRandom.current().nextInt(available.size)].first
                    val encodedTag = java.net.URLEncoder.encode(chosen, "UTF-8")
                    val result = getJson("https://api.redgifs.com/v2/gifs/search?type=g&order=trending&count=40&page=1&tags=" + encodedTag, token)
                    val gifs = result.optJSONArray("gifs") ?: org.json.JSONArray()
                    val urls = org.json.JSONArray()
                    val seen = hashSetOf<String>()
                    for (i in 0 until gifs.length()) {
                        val media = gifs.optJSONObject(i)?.optJSONObject("urls") ?: continue
                        val url = media.optString("hd").ifBlank { media.optString("sd") }
                        if (url.startsWith("https://") && seen.add(url)) urls.put(url)
                    }
                    if (urls.length() == 0) throw IllegalStateException("Random tag '" + chosen + "' has no GIF results")
                    runOnUiThread {
                        if (requestId == activeGoogleSearchRequest) {
                            sendGoogleImageCandidates(urls.toString(), requestId)
                            if (::webView.isInitialized) {
                                val msg = org.json.JSONObject.quote("Random tag: " + chosen + " · " + urls.length() + " GIFs")
                                webView.evaluateJavascript("document.getElementById('adultStatus') && (document.getElementById('adultStatus').textContent=" + msg + ")", null)
                            }
                        }
                    }
                    return@Thread
                }

                fun creatorItems(obj: org.json.JSONObject): org.json.JSONArray =
                    obj.optJSONArray("items") ?: obj.optJSONArray("creators") ?: obj.optJSONArray("users") ?: org.json.JSONArray()
                fun creatorUsername(item: org.json.JSONObject): String =
                    item.optString("username").ifBlank { item.optString("userName") }.trim()
                fun creatorDisplay(item: org.json.JSONObject): String =
                    item.optString("name").ifBlank { creatorUsername(item) }.trim()
                fun creatorMedia(username: String, mediaType: String): org.json.JSONArray {
                    val safe = java.net.URLEncoder.encode(username, "UTF-8")
                    val profile = getJson("https://api.redgifs.com/v2/users/" + safe + "/search?order=latest&count=40&page=1&type=" + mediaType, token)
                    val source = profile.optJSONArray("gifs") ?: profile.optJSONArray("images") ?: org.json.JSONArray()
                    val urls = org.json.JSONArray()
                    val seen = hashSetOf<String>()
                    for (i in 0 until source.length()) {
                        val media = source.optJSONObject(i)?.optJSONObject("urls") ?: continue
                        val url = media.optString("hd").ifBlank { media.optString("sd") }
                        if (url.startsWith("https://") && seen.add(url)) urls.put(url)
                    }
                    return urls
                }
                if (query == "RANDOM_ACTRESS" || query.startsWith("ACTRESS_SEARCH|")) {
                    val parts = query.split("|", limit = 3)
                    val searchName = if (parts[0] == "ACTRESS_SEARCH") parts.getOrElse(1) { "" }.trim() else ""
                    val mediaType = if (parts.getOrElse(2) { "gif" } == "image") "i" else "g"
                    val creators = mutableListOf<org.json.JSONObject>()
                    for (page in 1..20) {
                        val pageData = getJson("https://api.redgifs.com/v1/creators/search?page=" + page + "&order=latest", token)
                        val items = creatorItems(pageData)
                        if (items.length() == 0) break
                        for (i in 0 until items.length()) {
                            val item = items.optJSONObject(i) ?: continue
                            val username = creatorUsername(item)
                            if (username.isBlank()) continue
                            if (searchName.isBlank() || username.contains(searchName, true) || creatorDisplay(item).contains(searchName, true)) creators.add(item)
                        }
                        if (searchName.isNotBlank() && creators.size >= 50) break
                    }
                    if (creators.isEmpty()) throw IllegalStateException(if (searchName.isBlank()) "No creators found in RedGIFs directory" else "No creators matching '" + searchName + "' in RedGIFs directory")
                    val chosen = if (searchName.isBlank()) creators[java.util.concurrent.ThreadLocalRandom.current().nextInt(creators.size)] else creators.first()
                    val username = creatorUsername(chosen)
                    val media = creatorMedia(username, mediaType)
                    if (media.length() == 0) throw IllegalStateException("Creator '" + creatorDisplay(chosen) + "' has no media in this format")
                    runOnUiThread {
                        if (requestId == activeGoogleSearchRequest) {
                            sendGoogleImageCandidates(media.toString(), requestId)
                            if (::webView.isInitialized) {
                                val label = if (searchName.isBlank()) "Random creator: " else "Creator: "
                                val msg = org.json.JSONObject.quote(label + creatorDisplay(chosen) + " (@" + username + ") · " + media.length() + " files")
                                webView.evaluateJavascript("document.getElementById('adultStatus') && (document.getElementById('adultStatus').textContent=" + msg + ")", null)
                            }
                        }
                    }
                    return@Thread
                }

                val fields = query.split("|", limit = 4)
                if (fields.size < 4 || fields[0] != "TAGS") throw IllegalStateException("Invalid search request")
                val mediaType = if (fields[1] == "image") "i" else "g"
                val order = fields[2].takeIf { it in listOf("trending", "latest", "top7") } ?: "trending"
                val requestedTags = fields[3].split(",").map { it.trim() }.filter { it.isNotBlank() }.distinct()
                val resolvedTags = mutableListOf<String>()
                val missingTags = mutableListOf<String>()
                for (tag in requestedTags) {
                    val suggestions = getJsonArray("https://api.redgifs.com/v2/search/suggest?query=" + java.net.URLEncoder.encode(tag, "UTF-8"), token)
                    val key = tag.lowercase().replace(Regex("[^a-z0-9]+"), "")
                    val match = (0 until suggestions.length()).mapNotNull { i ->
                        val item = suggestions.optJSONObject(i) ?: return@mapNotNull null
                        val text = item.optString("text").trim()
                        if (text.isNotBlank() && item.optInt("gifs", 0) > 0 && text.lowercase().replace(Regex("[^a-z0-9]+"), "") == key) text else null
                    }.firstOrNull()
                    if (match != null) resolvedTags.add(match) else missingTags.add(tag)
                }
                if (missingTags.isNotEmpty()) throw IllegalStateException("Unknown RedGIFs tags: " + missingTags.joinToString(", "))
                val tagQuery = resolvedTags.joinToString("+")
                val tagParam = if (tagQuery.isBlank()) "" else "&tags=" + java.net.URLEncoder.encode(tagQuery, "UTF-8")
                val result = getJson("https://api.redgifs.com/v2/gifs/search?type=" + mediaType + "&order=" + order + "&count=40&page=1" + tagParam, token)
                val gifs = result.optJSONArray("gifs") ?: org.json.JSONArray()
                val urls = org.json.JSONArray()
                val seen = hashSetOf<String>()
                for (i in 0 until gifs.length()) {
                    val media = gifs.optJSONObject(i)?.optJSONObject("urls") ?: continue
                    val url = media.optString("hd").ifBlank { media.optString("sd") }
                    if (url.startsWith("https://") && seen.add(url)) urls.put(url)
                }
                val total = result.optInt("total", urls.length())
                val applied = if (resolvedTags.isEmpty()) "no tag filter" else resolvedTags.joinToString(", ")
                runOnUiThread {
                    if (requestId == activeGoogleSearchRequest) {
                        if (urls.length() > 0) {
                            sendGoogleImageCandidates(urls.toString(), requestId)
                            if (::webView.isInitialized) {
                                val msg = org.json.JSONObject.quote("Found " + total + " results · applied tags: " + applied)
                                webView.evaluateJavascript("document.getElementById('adultStatus') && (document.getElementById('adultStatus').textContent=" + msg + ")", null)
                            }
                        } else sendGoogleImageResult("", requestId)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (requestId == activeGoogleSearchRequest) {
                        sendGoogleImageResult("", requestId)
                        if (::webView.isInitialized) {
                            val msg = org.json.JSONObject.quote("RedGIFs search failed: " + (e.message ?: "network error"))
                            webView.evaluateJavascript("document.getElementById('adultStatus') && (document.getElementById('adultStatus').textContent=" + msg + ")", null)
                        }
                    }
                }
            }
        }.start()
    }

    // Search directly through the documented video-search API; no performer pre-lookup.
    private fun startAdultEmbedApiSearch(query: String, requestId: Int) {
        Thread {
            try {
                val raw = query.trim().take(100)
                val encoded = java.net.URLEncoder.encode(raw, "UTF-8")
                // Official documented browse/search endpoint. Avoid third-party mirrors:
                // their player URLs can point to unrelated domains and fail inside Android WebView.
                val url = "https://adultembed.com/api/database/browse/?orientation=all&sort=newest&page=1&page_size=40&search=" + encoded
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                val data = try {
                    c.requestMethod = "GET"
                    c.connectTimeout = 15000
                    c.readTimeout = 25000
                    c.instanceFollowRedirects = true
                    c.setRequestProperty("Accept", "application/json")
                    c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
                    c.setRequestProperty("X-Site-URL", "https://github.com/bet666a/albion-craft-android")
                    val code = c.responseCode
                    val stream = if (code in 200..299) c.inputStream else c.errorStream
                    val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
                    if (code !in 200..299) throw IllegalStateException("AdultEmbed API HTTP " + code + ": " + body.take(220))
                    org.json.JSONObject(body)
                } finally { c.disconnect() }
                if (data.optJSONArray("results") == null) throw IllegalStateException("AdultEmbed API: отсутствует список результатов")
                val source = data.optJSONArray("results") ?: org.json.JSONArray()
                val cards = org.json.JSONArray()
                val seen = hashSetOf<String>()
                for (i in 0 until source.length()) {
                    val item = source.optJSONObject(i) ?: continue
                    val id = item.optString("id").trim()
                    val title = item.optString("title").trim()
                    if (id.isBlank() || title.isBlank() || !seen.add(id)) continue
                    val thumb = item.optString("thumbnail").ifBlank { item.optString("poster") }.trim()
                    // Use AdultEmbed's canonical permanent player URL, never a third-party embed URL.
                    val player = "https://adultembed.com/player/embed/" + id + "/"
                    val duration = item.optString("duration").ifBlank {
                        val seconds = item.optInt("duration_seconds", 0)
                        if (seconds > 0) "%d:%02d".format(java.util.Locale.US, seconds / 60, seconds % 60) else ""
                    }
                    cards.put(org.json.JSONObject().put("id", id).put("title", title)
                        .put("duration", duration).put("thumbnail", if (thumb.startsWith("https://")) thumb else "")
                        .put("player", player))
                }

                runOnUiThread {
                    if (requestId != activeGoogleSearchRequest || !::webView.isInitialized) return@runOnUiThread
                    sendGoogleImageResult("", requestId)
                    val total = data.optInt("total", data.optInt("count", cards.length()))
                    val statusText = "AdultEmbed · " + raw + " · всего: " + total + " · на странице: " + cards.length()
                    val payload = org.json.JSONObject().put("results", cards).toString()
                    val safePayload = org.json.JSONObject.quote(payload)
                    val safeStatus = org.json.JSONObject.quote(statusText)
                    val script = """
                        (function(){
                          const statusEl=document.getElementById('adultStatus');
                          if(statusEl) statusEl.textContent=$safeStatus;
                          let box=document.getElementById('adultEmbedResults');
                          if(!box){box=document.createElement('section');box.id='adultEmbedResults';box.style.cssText='display:grid;grid-template-columns:repeat(auto-fit,minmax(145px,1fr));gap:12px;margin:14px 0 24px;';
                            if(statusEl) statusEl.insertAdjacentElement('afterend',box); else document.body.appendChild(box);}
                          box.replaceChildren();
                          const data=JSON.parse($safePayload);
                          data.results.forEach(v=>{
                            const card=document.createElement('article');
                            card.style.cssText='min-width:0;padding:9px;border:1px solid #d34eae;border-radius:14px;background:rgba(15,7,23,.96);color:#fff;';
                            if(v.thumbnail){const img=document.createElement('img');img.src=v.thumbnail;img.alt='';img.loading='lazy';img.style.cssText='width:100%;aspect-ratio:16/9;object-fit:cover;border-radius:9px;';card.appendChild(img);}
                            const title=document.createElement('div');title.textContent=v.title;title.style.cssText='font-size:14px;line-height:1.35;margin:8px 0;';card.appendChild(title);
                            if(v.duration){const dur=document.createElement('div');dur.textContent=v.duration;dur.style.cssText='font-size:12px;opacity:.75;margin-bottom:7px;';card.appendChild(dur);}
                            const btn=document.createElement('button');btn.type='button';btn.textContent='▶ Смотреть';btn.style.cssText='width:100%;padding:10px;border-radius:10px;border:1px solid #f45bc7;background:#a71980;color:white;font-weight:700;';
                            btn.addEventListener('click',()=>{
                              let frame=card.querySelector('iframe');
                              if(!frame){frame=document.createElement('iframe');frame.title=v.title;frame.allow='autoplay; fullscreen; encrypted-media';frame.allowFullscreen=true;frame.referrerPolicy='strict-origin-when-cross-origin';frame.style.cssText='display:block;width:100%;aspect-ratio:16/9;border:0;border-radius:9px;margin-top:8px;';card.appendChild(frame);}
                              frame.src=v.player;btn.textContent='↻ Перезагрузить';
                            });
                            card.appendChild(btn);box.appendChild(card);
                          });
                          if(!data.results.length){const empty=document.createElement('div');empty.textContent='По этому запросу видео не найдено. Попробуй другое название или имя исполнителя.';empty.style.cssText='padding:14px;color:#ffd5f2;';box.appendChild(empty);}
                        })();
                    """.trimIndent()
                    webView.evaluateJavascript(script, null)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (requestId == activeGoogleSearchRequest && ::webView.isInitialized) {
                        sendGoogleImageResult("", requestId)
                        val msg = "AdultEmbed: " + (e.message ?: "network error")
                        val safeMsg = org.json.JSONObject.quote(msg)
                        webView.evaluateJavascript("(function(){var s=document.getElementById('adultStatus');if(s)s.textContent=" +
                            safeMsg + ";if(typeof window.__albionAdultSearchError==='function')window.__albionAdultSearchError(" + safeMsg + ");})()", null)
                    }
                }
            }
        }.start()
    }

    private fun getJsonArray(url: String, bearer: String): org.json.JSONArray {
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        try {
            c.requestMethod = "GET"
            c.connectTimeout = 15000
            c.readTimeout = 20000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("Referer", "https://www.redgifs.com/")
            c.setRequestProperty("Authorization", "Bearer " + bearer)
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val body = stream.bufferedReader().use { it.readText() }
            if (code !in 200..299) throw IllegalStateException("Tag suggestions HTTP " + code)
            return org.json.JSONArray(body)
        } finally { c.disconnect() }
    }

    private fun startHiddenAdultMediaSearch(url: String) {
        runOnUiThread {
            if (!::googleSearchWebView.isInitialized || !::webView.isInitialized) return@runOnUiThread
            showingAdultSearchResults = false
            // Search in a background WebView; keep only the chosen media visible in the app UI.
            googleSearchWebView.visibility = View.VISIBLE
            googleSearchWebView.alpha = 0.01f
            googleSearchWebView.isClickable = false
            googleSearchWebView.isFocusable = false
            (googleSearchWebView.layoutParams as? FrameLayout.LayoutParams)?.let {
                it.topMargin = dp(76)
                it.bottomMargin = dp(0)
                googleSearchWebView.layoutParams = it
            }
            webView.visibility = View.VISIBLE
            webView.bringToFront()
            if (::searchResultsBackButton.isInitialized) searchResultsBackButton.visibility = View.GONE
            if (::nativeNavigationBar.isInitialized) nativeNavigationBar.bringToFront()
            googleSearchWebView.loadUrl(url)
        }
    }

    private fun hideAdultSearchResults() {
        if (!showingAdultSearchResults) return
        showingAdultSearchResults = false
        if (::googleSearchWebView.isInitialized) {
            googleSearchWebView.alpha = 0.01f
            googleSearchWebView.isClickable = false
            googleSearchWebView.isFocusable = false
            (googleSearchWebView.layoutParams as? FrameLayout.LayoutParams)?.let {
                it.topMargin = dp(76)
                it.bottomMargin = dp(0)
                googleSearchWebView.layoutParams = it
            }
        }
        if (::webView.isInitialized) {
            webView.visibility = View.VISIBLE
            webView.bringToFront()
        }
        if (::searchResultsBackButton.isInitialized) searchResultsBackButton.visibility = View.GONE
        if (::nativeNavigationBar.isInitialized) nativeNavigationBar.bringToFront()
    }

    private fun startGoogleImageSearch(query: String, mediaType: String, requestId: Int) {
        runOnUiThread {
            activeGoogleSearchRequest = requestId
            val adultSearch = query.startsWith("ALBION_ADULT|")
            activeMediaType = mediaType
            activeAdultSearch = adultSearch
            googleSearchAttempt = 0
            try {
                googleSearchWebView.stopLoading()
                val parts = if (adultSearch) query.split("|", limit = 3) else emptyList()
                val sourceDomain = if (adultSearch && parts.size >= 3) parts[1] else ""
                val rawQuery = if (adultSearch && parts.size >= 3) parts[2] else query
                val q = if (rawQuery.isBlank()) "adult" else rawQuery.take(900)
                activeAdultRawQuery = q.replace(Regex("\\s+"), " ").trim()
                activeAdultRequestId = requestId
                if (adultSearch && sourceDomain.trim().lowercase().removePrefix("www.") == "adultembed.com") { startAdultEmbedApiSearch(q, requestId); return@runOnUiThread }
                if (adultSearch) { startRedgifsApiSearch(q, requestId); return@runOnUiThread }
                val suppliedDomain = sourceDomain.trim().lowercase()
                adultGifSourceIndex = adultGifSources.indexOf(suppliedDomain).let { if (it >= 0) it else 0 }
                val encoded = java.net.URLEncoder.encode(q, "UTF-8")
                val url = if (adultSearch) {
                    buildAdultSearchUrl(adultGifSourceIndex)
                } else when (mediaType) {
                    "gif" -> {
                        activeGifQuery = q
                        gifSearchSourceIndex = 0
                        gifSearchUrl(q, gifSearchSourceIndex)
                    }
                    "video" -> "https://www.youtube.com/results?search_query=$encoded"
                    else -> "https://www.bing.com/images/search?q=$encoded"
                }
                if (adultSearch) startHiddenAdultMediaSearch(url)
                else {
                    hideAdultSearchResults()
                    googleSearchWebView.loadUrl(url)
                }
            } catch (_: Exception) {
                sendGoogleImageResult("", requestId)
            }
        }
    }

    private fun buildAdultSearchUrl(sourceIndex: Int): String {
        // Use RedGIFs native search instead of Bing image thumbnails.
        val query = activeAdultRawQuery.trim().ifBlank { "popular" }
        val slug = java.net.URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        return "https://www.redgifs.com/gifs/$slug"
    }

    private fun advanceAdultSource(requestId: Int) {
        runOnUiThread {
            if (!activeAdultSearch || activeMediaType != "gif" || requestId != activeAdultRequestId) return@runOnUiThread
            if (adultGifSourceIndex >= adultGifSources.lastIndex) {
                sendGoogleImageResult("", requestId)
                return@runOnUiThread
            }
            adultGifSourceIndex++
            googleSearchAttempt = 0
            googleSearchWebView.stopLoading()
            startHiddenAdultMediaSearch(buildAdultSearchUrl(adultGifSourceIndex))
        }
    }

    private fun gifSearchUrl(query: String, sourceIndex: Int): String {
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        val slug = encoded.replace("+", "-")
        return when (sourceIndex) {
            0 -> "https://giphy.com/search/" + slug
            1 -> "https://tenor.com/search/" + slug + "-gifs"
            2 -> "https://www.redgifs.com/gifs/" + slug
            else -> "https://www.google.com/search?tbm=isch&udm=2&q=" + encoded + "+animated+gif"
        }
    }

    private fun extractGoogleImageCandidates(view: WebView, requestId: Int) {
        if (requestId != activeGoogleSearchRequest) return
        val script = """
            (function(){
              const type = window.__albionMediaType || 'image';
              const found = [];
              const originalMedia = [];
              const add = (value, original = false) => {
                if (!value || typeof value !== 'string') return;
                try {
                  const u = new URL(value, location.href);
                  if (u.protocol !== 'https:' && u.protocol !== 'http:') return;
                  if (/logo|avatar|sprite|placeholder|favicon|bing\.com\/th\?|googlelogo/i.test(u.href)) return;
                  found.push(u.href);
                  if (original) originalMedia.push(u.href);
                } catch(e) {}
              };
              const parseMeta = anchor => {
                const raw = anchor.getAttribute('m') || anchor.getAttribute('data-m') || anchor.getAttribute('data-bm');
                if (!raw) return null;
                try { return JSON.parse(raw); }
                catch(e) {
                  try { return JSON.parse(decodeURIComponent(raw)); }
                  catch(e2) { return null; }
                }
              };
              const isRedGifs = /(^|\.)redgifs\.com$/i.test(location.hostname);
              if (isRedGifs) {
                // RedGIFs renders search cards with JavaScript; inspect cards, metadata and embedded media URLs.
                document.querySelectorAll('video, source, meta[property="og:video"], meta[property="og:video:url"], a[href*="/watch/"], [data-video], [data-src], [data-url]').forEach(el => {
                  [el.currentSrc, el.src, el.href, el.getAttribute('content'), el.getAttribute('data-video'),
                   el.getAttribute('data-src'), el.getAttribute('data-url'), el.getAttribute('data-original')].forEach(v => add(v, true));
                });
                const html = (document.documentElement ? document.documentElement.innerHTML : '').replace(/\\\\\\//g, '/').replace(/\\\\u0026/g, '&');
                (html.match(/https?:\\/\\/[^"'\\s<>]+?\\.(?:gif|mp4|webm)(?:\\?[^"'\\s<>]*)?/gi) || []).forEach(v => add(v, true));
              }
              const isNudeVista = /(^|\.)nudevista\.com$/i.test(location.hostname);
              if (isRedGifs) { /* handled above */ } else if (isNudeVista) {
                // Read real media URLs from NudeVista lazy-loaded result cards.
                document.querySelectorAll('img, video, source, a[href], meta[property="og:image"], meta[property="og:video"]').forEach(el => {
                  [
                    el.currentSrc, el.src, el.href, el.getAttribute('data-src'),
                    el.getAttribute('data-original'), el.getAttribute('data-lazy-src'),
                    el.getAttribute('data-image'), el.getAttribute('data-video'),
                    el.getAttribute('content'), el.getAttribute('poster')
                  ].forEach(add);
                  const srcset = el.getAttribute('srcset') || el.getAttribute('data-srcset') || '';
                  srcset.split(',').forEach(part => add(part.trim().split(/\s+/)[0]));
                });
              }
              if (type === 'video') {
                document.querySelectorAll('a[href]').forEach(a => {
                  try {
                    const u = new URL(a.href, location.href);
                    if (u.hostname.includes('youtube.com') && (u.pathname === '/watch' || u.pathname.startsWith('/shorts/'))) {
                      const id = u.searchParams.get('v') || u.pathname.split('/').filter(Boolean).pop();
                      if (id) found.push('https://www.youtube.com/watch?v=' + id);
                      return;
                    }
                    if (u.hostname === 'youtu.be') {
                      found.push('https://www.youtube.com/watch?v=' + u.pathname.slice(1));
                      return;
                    }
                    if (a.matches('a.mc_vtvc, a[data-bm], a.videopreview, a[href*="watch"]')) add(u.href);
                  } catch(e) {}
                });
                document.querySelectorAll('video, source').forEach(el => {
                  add(el.currentSrc || el.src || el.getAttribute('src'));
                });
                const html = document.documentElement ? document.documentElement.innerHTML : '';
                (html.match(/https?:\/\/[^"'\s<>]+?\.(?:mp4|webm)(?:\?[^"'\s<>]*)?/gi) || []).forEach(add);
              } else {
                document.querySelectorAll('a.iusc, a[data-m], [data-m]').forEach(a => {
                  const m = parseMeta(a);
                  if (m) {
                    if (m.murl || m.mediaUrl) add(m.murl || m.mediaUrl, true);
                    else add(m.turl);
                  }
                });
                document.querySelectorAll('img.mimg').forEach(img => {
                  const anchor = img.closest('a.iusc');
                  const m = anchor ? parseMeta(anchor) : null;
                  if (m && m.murl) add(m.murl, true);
                  else add(img.getAttribute('data-src') || img.getAttribute('src'));
                });
                document.querySelectorAll('video, source').forEach(el => {
                  add(el.currentSrc || el.src || el.getAttribute('src'));
                });
                document.querySelectorAll('img, source').forEach(el => {
                  add(el.currentSrc || el.src || el.getAttribute('data-src') ||
                      el.getAttribute('data-original') || el.getAttribute('data-image'));
                });
                const html = document.documentElement ? document.documentElement.innerHTML : '';
                (html.match(/https?:\/\/[^"'\s<>]+?\.(?:jpe?g|png|webp|avif|gif|mp4|webm)(?:\?[^"'\s<>]*)?/gi) || []).forEach(add);
              }
              // Google Images stores original media URLs in imgres link parameters.
              document.querySelectorAll('a[href]').forEach(a => {
                try {
                  const u = new URL(a.href, location.href);
                  if (u.pathname.includes('/imgres')) {
                    add(u.searchParams.get('imgurl'));
                    add(u.searchParams.get('mediaurl'));
                  }
                } catch(e) {}
              });
              document.querySelectorAll('[data-iurl],[data-ou],[data-fullres],[data-src],[data-original]').forEach(el => {
                ['data-iurl','data-ou','data-fullres','data-src','data-original'].forEach(k => add(el.getAttribute(k)));
              });
              const unique = Array.from(new Set(found)).filter(u => {
                try { const x=new URL(u); return !/google\.com|gstatic\.com|googleusercontent\.com|bing\.com|microsoft\.com/i.test(x.hostname) && !/\.(?:svg|ico)(?:[?#]|$)/i.test(x.href); }
                catch(e) { return false; }
              });
              const originals = Array.from(new Set(originalMedia));
              const filtered = type === 'gif'
                // Prefer real GIF files and accept looping MP4/WebM from GIF-first platforms; reject still photos.
                ? unique.filter(u => /\.(?:gif|mp4|webm)(?:[?#]|$)/i.test(u))
                : type === 'video'
                  ? unique.filter(u => /\.(?:mp4|webm)(?:[?#]|$)/i.test(u))
                  : (originals.length ? originals : unique.filter(u => !/\.(?:js|css|json|xml|html?)(?:[?#]|$)/i.test(u)));
              GoogleImageBridge.onCandidates(JSON.stringify(filtered.slice(0, 40)));
            })();
        """.trimIndent()
        view.evaluateJavascript(script, null)
    }

    private fun sendGoogleImageResult(url: String, requestId: Int) {
        runOnUiThread {
            if (::webView.isInitialized) {
                val safeUrl = org.json.JSONObject.quote(url)
                webView.evaluateJavascript("window.__albionGoogleImageResult && window.__albionGoogleImageResult($safeUrl,$requestId)", null)
            }
        }
    }

    private fun sendGoogleImageCandidates(json: String, requestId: Int) {
        runOnUiThread {
            if (::webView.isInitialized) {
                val safeJson = org.json.JSONObject.quote(json)
                webView.evaluateJavascript("window.__albionGoogleImageCandidates && window.__albionGoogleImageCandidates($safeJson,$requestId)", null)
            }
        }
    }

    inner class GoogleImageBridge {
        @JavascriptInterface fun onCandidates(json: String) {
            runOnUiThread {
                val candidates = try { org.json.JSONArray(json) } catch (_: Exception) { org.json.JSONArray() }
                if (candidates.length() > 0) {
                    val requestId = activeGoogleSearchRequest
                    sendGoogleImageCandidates(candidates.toString(), requestId)
                } else if (googleSearchAttempt++ < 3) {
                    val requestId = activeGoogleSearchRequest
                    googleSearchHandler.postDelayed({
                        if (requestId == activeGoogleSearchRequest && ::googleSearchWebView.isInitialized) {
                            extractGoogleImageCandidates(googleSearchWebView, requestId)
                        }
                    }, 2200)
                } else if (activeAdultSearch && activeMediaType == "gif" && adultGifSourceIndex < adultGifSources.lastIndex) {
                    advanceAdultSource(activeGoogleSearchRequest)
                } else if (activeMediaType == "gif" && gifSearchSourceIndex < 3 && !activeAdultSearch) {
                    val requestId = activeGoogleSearchRequest
                    gifSearchSourceIndex += 1
                    googleSearchAttempt = 0
                    googleSearchWebView.stopLoading()
                    googleSearchWebView.loadUrl(gifSearchUrl(activeGifQuery, gifSearchSourceIndex))
                } else if (activeMediaType == "gif" && !activeAdultSearch) {
                    // Some GIF providers expose a search page instead of a direct media URL.
                    sendGoogleImageResult(gifSearchUrl(activeGifQuery, gifSearchSourceIndex), activeGoogleSearchRequest)
                } else {
                    sendGoogleImageResult("", activeGoogleSearchRequest)
                }
            }
        }
    }

    private fun scheduleKillboard(enabled: Boolean) {
        val work = WorkManager.getInstance(this)
        if (!enabled) { work.cancelUniqueWork("albion-killboard-poll"); return }
        val request = PeriodicWorkRequestBuilder<KillboardWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        work.enqueueUniquePeriodicWork("albion-killboard-poll", ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    inner class AlbionBridge {
        // Keep adult favorites in native app storage so they survive WebView reloads,
        // app restarts, and changes to the WebView's file:// origin.
        @JavascriptInterface fun loadAdultFavorites(): String {
            return synchronized(this@MainActivity) {
                try {
                    val file = java.io.File(filesDir, "albion_adult_favorites.json")
                    val stored = if (file.exists()) file.readText(Charsets.UTF_8) else
                        getSharedPreferences("albion_adult_media", MODE_PRIVATE).getString("favorites_v1", "[]") ?: "[]"
                    org.json.JSONArray(stored).toString()
                } catch (_: Exception) { "[]" }
            }
        }

        @JavascriptInterface fun saveAdultFavorites(json: String): String {
            val safeJson = try { org.json.JSONArray(json).toString() } catch (e: Exception) {
                return "ERROR: invalid JSON"
            }
            return synchronized(this@MainActivity) {
                try {
                    val target = java.io.File(filesDir, "albion_adult_favorites.json")
                    val temp = java.io.File(filesDir, "albion_adult_favorites.tmp")
                    temp.writeText(safeJson, Charsets.UTF_8)
                    java.nio.file.Files.move(
                        temp.toPath(), target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE
                    )
                    val prefsSaved = getSharedPreferences("albion_adult_media", MODE_PRIVATE)
                        .edit().putString("favorites_v1", safeJson).commit()
                    if (!prefsSaved) "ERROR: preferences write failed"
                    else "OK:" + org.json.JSONArray(safeJson).length()
                } catch (e: Exception) {
                    runCatching { java.io.File(filesDir, "albion_adult_favorites.tmp").delete() }
                    "ERROR: " + (e.message ?: e.javaClass.simpleName)
                }
            }
        }

        @JavascriptInterface fun getFavoriteStorageStatus(): String {
            return synchronized(this@MainActivity) {
                try {
                    val file = java.io.File(filesDir, "albion_adult_favorites.json")
                    val raw = if (file.exists()) file.readText(Charsets.UTF_8)
                        else getSharedPreferences("albion_adult_media", MODE_PRIVATE).getString("favorites_v1", "[]") ?: "[]"
                    "READ_OK:" + org.json.JSONArray(raw).length() + ":file=" + file.exists()
                } catch (e: Exception) { "READ_ERROR:" + (e.message ?: e.javaClass.simpleName) }
            }
        }

        @JavascriptInterface fun searchGoogleImage(query: String, mediaType: String, requestId: Int) {
            startGoogleImageSearch(query, mediaType, requestId)
        }

        @JavascriptInterface fun autocompleteRedgifs(kind: String, text: String, requestId: Int) {
            Thread {
                try {
                    val ua = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36"
                    fun fetch(url: String, bearer: String): String {
                        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                        try {
                            c.connectTimeout = 10000; c.readTimeout = 12000
                            c.setRequestProperty("User-Agent", ua)
                            c.setRequestProperty("Accept", "application/json")
                            c.setRequestProperty("Referer", "https://www.redgifs.com/")
                            c.setRequestProperty("Authorization", "Bearer " + bearer)
                            val code = c.responseCode
                            val stream = if (code in 200..299) c.inputStream else c.errorStream
                            val body = stream.bufferedReader().use { it.readText() }
                            if (code !in 200..299) throw IllegalStateException("HTTP " + code)
                            return body
                        } finally { c.disconnect() }
                    }
                    val auth = java.net.URL("https://api.redgifs.com/v2/auth/temporary").openConnection() as java.net.HttpURLConnection
                    val token = try {
                        auth.setRequestProperty("User-Agent", ua)
                        org.json.JSONObject(auth.inputStream.bufferedReader().use { it.readText() }).optString("token")
                    } finally { auth.disconnect() }
                    if (token.isBlank()) throw IllegalStateException("No API token")
                    val q = text.trim()
                    val result = org.json.JSONArray()
                    if (q.length >= 2 && kind == "tag") {
                        val encoded = java.net.URLEncoder.encode(q, "UTF-8")
                        val data = org.json.JSONArray(fetch("https://api.redgifs.com/v2/search/suggest?query=" + encoded, token))
                        for (i in 0 until minOf(data.length(), 12)) {
                            val item = data.optJSONObject(i) ?: continue
                            val name = item.optString("text").trim()
                            val count = item.optInt("gifs", 0)
                            if (name.isNotBlank() && count > 0) {
                                result.put(org.json.JSONObject().put("label", name).put("value", name).put("count", count))
                            }
                        }
                    } else if (q.length >= 2 && kind == "creator") {
                        val seen = hashSetOf<String>()
                        for (page in 1..12) {
                            val url = "https://api.redgifs.com/v1/creators/search?page=" + page + "&order=latest"
                            val obj = org.json.JSONObject(fetch(url, token))
                            val items = obj.optJSONArray("items") ?: obj.optJSONArray("creators") ?: obj.optJSONArray("users") ?: org.json.JSONArray()
                            if (items.length() == 0) break
                            for (i in 0 until items.length()) {
                                val item = items.optJSONObject(i) ?: continue
                                val username = item.optString("username").ifBlank { item.optString("userName") }.trim()
                                val display = item.optString("name").ifBlank { username }.trim()
                                if (username.isNotBlank() && (username.contains(q, true) || display.contains(q, true)) && seen.add(username)) {
                                    result.put(org.json.JSONObject().put("label", display).put("value", username).put("count", item.optInt("followers", 0)))
                                }
                            }
                            if (result.length() >= 12) break
                        }
                    }
                    runOnUiThread {
                        if (::webView.isInitialized) {
                            val safe = org.json.JSONObject.quote(result.toString())
                            webView.evaluateJavascript("window.__albionAutocompleteResult && window.__albionAutocompleteResult(" +
                                org.json.JSONObject.quote(kind) + "," + safe + "," + requestId + ")", null)
                        }
                    }
                } catch (_: Exception) {
                    runOnUiThread {
                        if (::webView.isInitialized) webView.evaluateJavascript(
                            "window.__albionAutocompleteResult && window.__albionAutocompleteResult(" +
                            org.json.JSONObject.quote(kind) + ",'[]'," + requestId + ")", null)
                    }
                }
            }.start()
        }

        @JavascriptInterface fun advanceAdultSearch(requestId: Int) {
            advanceAdultSource(requestId)
        }

        @JavascriptInterface fun openExternalUrl(url: String) {
            runOnUiThread {
                try {
                    val uri = android.net.Uri.parse(url)
                    if (uri.scheme != "https" && uri.scheme != "http") return@runOnUiThread
                    startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri))
                } catch (_: Exception) {
                    android.widget.Toast.makeText(this@MainActivity, "Не удалось открыть источник", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface fun openTorUrl(url: String) {
            runOnUiThread {
                try {
                    val uri = android.net.Uri.parse(url)
                    if (uri.scheme != "https" || uri.host?.lowercase()?.endsWith(".onion") != true) {
                        webView.evaluateJavascript("window.__albionTorStatus('Нужен HTTPS-адрес .onion')", null)
                        return@runOnUiThread
                    }
                    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
                        .setPackage("org.torproject.torbrowser")
                    startActivity(intent)
                    webView.evaluateJavascript("window.__albionTorStatus('Адрес открыт в Tor Browser')", null)
                } catch (_: Exception) {
                    webView.evaluateJavascript("window.__albionTorStatus('Tor Browser не найден. Установи официальный Tor Browser для Android и повтори попытку.')", null)
                    android.widget.Toast.makeText(this@MainActivity, "Установи Tor Browser для Android", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }


        @JavascriptInterface fun saveDownloadedBlob(base64Data: String, mimeType: String, requestedName: String) {
            runOnUiThread {
                try {
                    if (base64Data.isBlank() || base64Data.length > 180_000_000) {
                        android.widget.Toast.makeText(this@MainActivity, "Файл пустой или слишком большой", android.widget.Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    val bytes = android.util.Base64.decode(base64Data, android.util.Base64.DEFAULT)
                    val safeName = requestedName.substringAfterLast('/').substringAfterLast('\\\\')
                        .replace(Regex("[\\\\/:*?\\"<>|]"), "_").take(120).ifBlank { "albion-video" }
                    val extension = when {
                        safeName.contains('.') -> ""
                        mimeType.contains("mp4") -> ".mp4"
                        mimeType.contains("webm") -> ".webm"
                        mimeType.contains("jpeg") -> ".jpg"
                        mimeType.contains("png") -> ".png"
                        else -> ".bin"
                    }
                    val fileName = safeName + extension
                    if (android.os.Build.VERSION.SDK_INT >= 29) {
                        val values = android.content.ContentValues().apply {
                            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
                            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                        }
                        val uri = contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                            ?: throw IllegalStateException("Не удалось создать файл")
                        contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                            ?: throw IllegalStateException("Не удалось записать файл")
                    } else {
                        val dir = getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)
                            ?: throw IllegalStateException("Папка загрузок недоступна")
                        dir.mkdirs()
                        java.io.File(dir, fileName).writeBytes(bytes)
                    }
                    android.widget.Toast.makeText(this@MainActivity, "Сохранено в «Загрузки»: $fileName", android.widget.Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    android.widget.Toast.makeText(this@MainActivity, "Ошибка сохранения: ${e.message ?: "ошибка"}", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }

        @JavascriptInterface fun setPlayer(id: String, name: String, server: String) {
            val prefs = getSharedPreferences("albion_killboard", MODE_PRIVATE)
            val changed = prefs.getString("player_id", null) != id || prefs.getString("server", "europe") != server
            prefs.edit().putString("player_id", id).putString("player_name", name).putString("server", server).apply()
            if (changed) prefs.edit().putBoolean("baseline_initialized", false).apply()
        }
        @JavascriptInterface fun setMonitoring(enabled: Boolean) {
            getSharedPreferences("albion_killboard", MODE_PRIVATE).edit().putBoolean("notifications_enabled", enabled).apply()
            scheduleKillboard(enabled)
            if (enabled && android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 4102)
        }

        @JavascriptInterface fun getExpensiveReports(): String {
            val prefs = getSharedPreferences("albion_killboard", MODE_PRIVATE)
            return prefs.getString("expensive_reports", "[]") ?: "[]"
        }

        @JavascriptInterface fun marketPrices(idsJson: String, server: String): String {
            return try {
                val ids=org.json.JSONArray(idsJson)
                val host=when(server.lowercase()){"west"->"west.albion-online-data.com";"east"->"east.albion-online-data.com";else->"europe.albion-online-data.com"}
                val encoded=(0 until ids.length()).map{java.net.URLEncoder.encode(ids.optString(it),"UTF-8")}.distinct().joinToString(",")
                if(encoded.isBlank()) "[]" else {
                    val c=java.net.URL("https://$host/api/v2/stats/prices/$encoded.json?locations=Caerleon,Bridgewatch,Fort%20Sterling,Lymhurst,Martlock,Thetford,Brecilien&qualities=1,2,3,4,5").openConnection() as java.net.HttpURLConnection
                    c.connectTimeout=15000;c.readTimeout=20000;c.setRequestProperty("User-Agent","AlbionCraftAndroid/1.4")
                    try{if(c.responseCode in 200..299)c.inputStream.bufferedReader().use{it.readText()}else"[]"}finally{c.disconnect()}
                }
            }catch(_:Exception){"[]"}
        }

        @JavascriptInterface fun gameInfo(path: String, server: String): String {
            val host = when (server.lowercase()) {
                "west" -> "https://gameinfo.albiononline.com/api/gameinfo"
                "east" -> "https://gameinfo-sgp.albiononline.com/api/gameinfo"
                else -> "https://gameinfo-ams.albiononline.com/api/gameinfo"
            }
            if (!path.startsWith("/") || path.contains("..")) return """{"error":"Invalid API path"}"""
            val connection = (java.net.URL(host + path).openConnection() as java.net.HttpURLConnection)
            connection.connectTimeout = 15000
            connection.readTimeout = 15000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "AlbionCraftAndroid/1.3")
            return try {
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
                if (code in 200..299) body else """{"error":"HTTP $code"}"""
            } catch (e: Exception) {
                """{"error":${org.json.JSONObject.quote(e.message ?: "Network error")}}"""
            } finally { connection.disconnect() }
        }
    }

    private val enhancements = """
        (function () {
          if (window.__albionEnhancementsInstalled === true) return;

          const byId = id => document.getElementById(id);
          const itemSelect = byId('item');
          const categorySelect = byId('category');
          const enchantData = window.albionEnchantedRecipes || {};
          // Calculator enhancements are optional; other tabs must initialize independently.
          if (itemSelect && categorySelect) {
          function canonicalItemId(id) {
            if (enchantData[id]) return id;
            const special = {
              T2_MEAL_SALAD_BEAN: 'T2_MEAL_SALAD',
              T8_MEAL_BISCUITS_DRAKE: 'T8_MEAL_SPECIAL_FOOD_DRAKE_EGG',
              T1_MEAL_FISH: 'T1_MEAL_GRILLEDFISH',
              T1_MEAL_SALAD_SEAWEED: 'T1_MEAL_SEAWEEDSALAD'
            };
            if (special[id] && enchantData[special[id]]) return special[id];
            const candidates = [
              id.replace(/_AVALONIAN$/, '_AVALON'),
              id.replace(/_FISH_[A-Z]+$/, '_FISH'),
              id.replace(/_GIANT$/, '_REVIVE'),
              id.replace(/_RESISTANCE$/, '_STONESKIN')
            ];
            return candidates.find(candidate => candidate !== id && enchantData[candidate]) || id;
          }

          const extraMaterialNames = {
            T1_FISHSAUCE_LEVEL1: { ru: 'Базовый рыбный соус', en: 'Basic Fish Sauce' },
            T1_FISHSAUCE_LEVEL2: { ru: 'Изысканный рыбный соус', en: 'Fancy Fish Sauce' },
            T1_FISHSAUCE_LEVEL3: { ru: 'Особый рыбный соус', en: 'Special Fish Sauce' },
            T1_ALCHEMY_EXTRACT_LEVEL1: { ru: 'Базовый арканический экстракт', en: 'Basic Arcane Extract' },
            T1_ALCHEMY_EXTRACT_LEVEL2: { ru: 'Улучшенный арканический экстракт', en: 'Refined Arcane Extract' },
            T1_ALCHEMY_EXTRACT_LEVEL3: { ru: 'Чистый арканический экстракт', en: 'Pure Arcane Extract' }
          };

          const itemField = itemSelect.closest('.field');
          const tierField = document.createElement('div');
          tierField.className = 'field';
          tierField.innerHTML = '<label id="tierLabel">Тир</label><select id="tier"><option value="all">Все тиры</option><option value="1">T1</option><option value="2">T2</option><option value="3">T3</option><option value="4">T4</option><option value="5">T5</option><option value="6">T6</option><option value="7">T7</option><option value="8">T8</option></select>';
          itemField.after(tierField);

          const enchantField = document.createElement('div');
          enchantField.className = 'field';
          enchantField.innerHTML = '<label id="enchantLabel">Зачарование</label><select id="enchantment"></select>';
          tierField.after(enchantField);

          const tier = byId('tier');
          const enchantment = byId('enchantment');
          let catalog = [];
          let filterBusy = false;
          let requestTimer = null;

          function isRussian() {
            return byId('langBtn') && byId('langBtn').textContent.trim() === 'EN';
          }

          function labels() {
            byId('tierLabel').textContent = isRussian() ? 'Тир' : 'Tier';
            byId('enchantLabel').textContent = isRussian() ? 'Зачарование' : 'Enchantment';
            tier.options[0].textContent = isRussian() ? 'Все тиры' : 'All tiers';
          }

          function populateEnchantments() {
            const base = current();
            const records = enchantData[canonicalItemId(base.id)] || {};
            const levels = Object.keys(records).map(Number).filter(n => n >= 1 && n <= 3).sort();
            const previous = enchantment.value || localStorage.getItem('albionEnchantment') || '0';
            enchantment.innerHTML = '';
            const zero = document.createElement('option');
            zero.value = '0';
            zero.textContent = '.0';
            enchantment.appendChild(zero);
            levels.forEach(level => {
              const option = document.createElement('option');
              option.value = String(level);
              option.textContent = '.' + level;
              enchantment.appendChild(option);
            });
            enchantment.disabled = levels.length === 0;
            enchantment.value = levels.includes(Number(previous)) ? String(previous) : '0';
            localStorage.setItem('albionEnchantment', enchantment.value);
            return levels;
          }

          function captureCatalog() {
            catalog = Array.from(itemSelect.options).map(o => ({ value: o.value, text: o.textContent }));
            applyTier();
            populateEnchantments();
          }

          function applyTier() {
            if (filterBusy) return;
            filterBusy = true;
            const previous = itemSelect.value;
            const wanted = tier.value;
            const filtered = wanted === 'all'
              ? catalog
              : catalog.filter(o => new RegExp('^T' + wanted + '_').test(o.value));
            itemSelect.innerHTML = '';
            filtered.forEach(o => {
              const option = document.createElement('option');
              option.value = o.value;
              option.textContent = o.text;
              itemSelect.appendChild(option);
            });
            itemSelect.disabled = filtered.length === 0;
            if (filtered.length) itemSelect.value = filtered.some(o => o.value === previous) ? previous : filtered[0].value;
            localStorage.setItem('albionTierFilter', wanted);
            filterBusy = false;
            if (itemSelect.value !== previous) itemSelect.dispatchEvent(new Event('change', { bubbles: true }));
            populateEnchantments();
            if (typeof render === 'function') render();
          }

          const savedTier = localStorage.getItem('albionTierFilter') || 'all';
          if (Array.from(tier.options).some(o => o.value === savedTier)) tier.value = savedTier;
          captureCatalog();
          tier.addEventListener('change', applyTier);
          categorySelect.addEventListener('change', captureCatalog);
          itemSelect.addEventListener('change', function () {
            populateEnchantments();
            const match = itemSelect.value.match(/^T([1-8])_/);
            if (match && tier.value !== 'all' && tier.value !== match[1]) {
              tier.value = match[1];
              localStorage.setItem('albionTierFilter', tier.value);
            }
          });
          enchantment.addEventListener('change', function () {
            localStorage.setItem('albionEnchantment', enchantment.value);
            render();
            scheduleRefresh();
          });
          if (byId('langBtn')) byId('langBtn').addEventListener('click', function () {
            window.setTimeout(labels, 50);
          });
          labels();

          function selectedRecipe() {
            const base = current();
            const level = Number(enchantment.value || 0);
            const canonicalId = canonicalItemId(base.id);
            const recipe = enchantData[canonicalId] && enchantData[canonicalId][String(level)];
            if (!recipe) return base;
            const ingredients = recipe.ingredients.map(material => {
              const original = base.ingredients.find(i => i.id === material.id);
              const extra = extraMaterialNames[material.id] || {};
              return {
                id: material.id,
                ru: original ? original.ru : (extra.ru || material.id),
                en: original ? original.en : (extra.en || material.id),
                qty: material.qty,
                returnable: material.returnable !== false
              };
            });
            return {
              ...base,
              id: level ? canonicalId + '@' + level : canonicalId,
              yield: recipe.yield || base.yield,
              focus: recipe.focus || 0,
              ingredients: ingredients,
              enchantment: level
            };
          }

          // Update all item images from the official Albion render service.
          function prepareImages(root) {
            (root || document).querySelectorAll('img').forEach(img => {
              if (img.dataset.albionPrepared) return;
              img.dataset.albionPrepared = '1';
              img.loading = 'lazy';
              img.referrerPolicy = 'strict-origin-when-cross-origin';
              img.onerror = function () {
                this.onerror = null;
                const row = this.closest('.ingredient');
                const itemId = row && row.querySelector('small')
                  ? row.querySelector('small').textContent.split(' ')[0] : '';
                if (itemId && !this.src.includes('/' + itemId + '.png')) {
                  this.src = 'https://render.albiononline.com/v1/item/' + encodeURIComponent(itemId) + '.png?quality=1&size=64';
                } else {
                  this.style.display = 'none';
                }
              };
            });
          }
          prepareImages(document);
          new MutationObserver(records => records.forEach(record => record.addedNodes.forEach(node => {
            if (node.nodeType === 1) prepareImages(node);
          }))).observe(document.body, { childList: true, subtree: true });

          // Replace display/calculation with exact enchanted recipes from the game item data.
          render = function () {
            const r = selectedRecipe();
            if (!r) return;
            const n = Math.max(1, Math.floor(+byId('cycles').value || 1));
            const level = Number(enchantment.value || 0);
            byId('productImg').src = 'https://render.albiononline.com/v1/item/' + encodeURIComponent(r.id) + '.png?quality=1&size=128';
            byId('productName').textContent = (isRussian() ? r.ru : r.en) + (level ? ' .' + level : '');
            byId('productMeta').textContent = r.id + ' · T' + (r.tier || '?') + (level ? '.' + level : '.0');
            byId('productYield').textContent = (isRussian() ? 'Выход за цикл' : 'Output per cycle') + ': '
              + r.yield + ' · ' + (isRussian() ? 'Всего' : 'Total') + ': ' + n * r.yield;
            const rows = r.ingredients.map(i => {
              const q = i.qty * n;
              const p = quote(i.id, byId('buyCity').value);
              const unit = byId('buyMode').value === 'instant' ? p.sell_price_min : p.buy_price_max;
              const dateKey = byId('buyMode').value === 'instant' ? 'sell_price_min_date' : 'buy_price_max_date';
              const date = p[dateKey];
              const priceDate = date && validDate(date) ? validDate(date).toLocaleString() : '—';
              return '<div class="ingredient"><img src="https://render.albiononline.com/v1/item/' + i.id
                + '.png?size=64" alt="' + i.en + '"><div><b>' + (isRussian() ? i.ru : i.en)
                + '</b><small>' + i.id + ' · ' + (isRussian() ? 'цена' : 'price') + ': '
                + (unit > 0 ? fmt(unit) : '—') + ' · ' + priceDate + '</small></div><div class="qty">'
                + fmt(q) + '<div class="price">' + (i.returnable ? (isRussian() ? 'возвратный' : 'returnable')
                : (isRussian() ? 'без возврата' : 'no return')) + '</div></div></div>';
            }).join('');
            byId('ingredients').innerHTML = rows || '<div class="status">No recipe data</div>';
            calculate();
          };

          calculate = function () {
            const r = selectedRecipe();
            if (!r) return;
            const n = Math.max(1, Math.floor(+byId('cycles').value || 1));
            const focused = byId('focus').checked;
            const city = byId('craftCity').value;
            const royalCities = ['Bridgewatch', 'Caerleon', 'Fort Sterling', 'Lymhurst', 'Martlock', 'Thetford', 'Brecilien'];
            let bonus = royalCities.includes(city) ? 18 : 0;
            const food = r.category === 'Еда';
            if ((food && city === 'Caerleon') || (!food && city === 'Brecilien')) bonus += 15;
            bonus += (+byId('daily').value || 0) + (+byId('extraBonus').value || 0) + (focused ? 59 : 0);
            const rrr = bonus / (100 + bonus);
            let gross = 0, net = 0, missing = [];
            r.ingredients.forEach(i => {
              const p = quote(i.id, byId('buyCity').value);
              const unit = byId('buyMode').value === 'instant' ? p.sell_price_min : p.buy_price_max;
              const amount = i.qty * n;
              gross += (unit || 0) * amount;
              const returned = i.returnable ? amount * rrr : 0;
              net += Math.max(0, amount - returned) * (unit || 0);
              if (!(unit > 0)) missing.push(i.id);
            });
            const product = quote(r.id, byId('sellCity').value);
            const sell = byId('saleMode').value === 'order' ? product.sell_price_min : product.buy_price_max;
            const total = n * r.yield;
            const grossRevenue = (sell || 0) * total;
            const tax = byId('premium').value === 'yes' ? 0.04 : 0.08;
            const orderFee = byId('saleMode').value === 'order' ? 0.025 : 0;
            const revenue = grossRevenue * (1 - tax - orderFee);
            const profit = revenue - net;
            byId('cost').textContent = fmt(gross);
            byId('netCost').textContent = missing.length ? '—' : fmt(net);
            byId('revenue').textContent = sell > 0 ? fmt(revenue) : '—';
            byId('profit').textContent = sell > 0 && !missing.length ? fmt(profit) : '—';
            byId('profit').className = sell > 0 && profit >= 0 ? 'profit' : 'loss';
            byId('perCycle').textContent = sell > 0 && !missing.length ? fmt(profit / n) : '—';
            byId('rrr').textContent = (rrr * 100).toFixed(2) + '%';
            if (focused) {
              byId('focusCost').textContent = r.focus
                ? (isRussian() ? 'Расход фокуса за цикл: ' : 'Focus per cycle: ') + fmt(r.focus)
                  + (isRussian() ? ' · всего: ' : ' · total: ') + fmt(r.focus * n)
                : (isRussian() ? 'Расход фокуса не указан в игровых данных.' : 'Focus cost is not available in game data.');
            } else byId('focusCost').textContent = '';
            byId('apiStatus').textContent = missing.length
              ? (isRussian() ? 'Нет котировок для: ' : 'Missing quotes: ') + missing.join(', ')
              : (isRussian() ? 'Котировки ингредиентов найдены.' : 'Ingredient quotes found.');
          };

          function validDate(value) {
            if (!value) return null;
            const date = new Date(String(value).endsWith('Z') ? value : value + 'Z');
            if (!Number.isFinite(date.getTime()) || date.getUTCFullYear() < 2000) return null;
            return date;
          }

          function selectedPrice(row, field) {
            if (!row) return 0;
            const value = Number(row[field] || 0);
            return Number.isFinite(value) && value > 0 ? value : 0;
          }

          function currentQuotes() {
            const recipe = selectedRecipe();
            if (!recipe) return { missing: [], ages: [] };
            const buyCity = byId('buyCity').value;
            const sellCity = byId('sellCity').value;
            const buyField = byId('buyMode').value === 'instant' ? 'sell_price_min' : 'buy_price_max';
            const sellField = byId('saleMode').value === 'order' ? 'sell_price_min' : 'buy_price_max';
            const required = recipe.ingredients.map(i => ({ id: i.id, city: buyCity, field: buyField }))
              .concat([{ id: recipe.id, city: sellCity, field: sellField }]);
            const missing = [], ages = [];
            required.forEach(q => {
              const row = prices[q.id + '|' + q.city];
              if (!selectedPrice(row, q.field)) missing.push(q.id + ' (' + q.city + ')');
              const date = row && validDate(row[q.field + '_date']);
              if (date) ages.push(Date.now() - date.getTime());
            });
            return { missing, ages };
          }

          function updateQuoteStatus(prefix) {
            const q = currentQuotes();
            const stale = q.ages.some(age => age > 24 * 60 * 60 * 1000);
            if (q.missing.length) {
              byId('apiStatus').textContent = prefix + ' ' + (isRussian() ? 'Нет котировок для: ' : 'Missing quotes: ') + q.missing.join(', ');
            } else if (stale) {
              byId('apiStatus').textContent = prefix + ' ' + (isRussian() ? 'Есть котировки старше 24 часов.' : 'Some quotes are older than 24 hours.');
            } else {
              byId('apiStatus').textContent = prefix + ' ' + (isRussian() ? 'Все нужные котировки найдены.' : 'All required quotes found.');
            }
            byId('priceStamp').textContent = stale
              ? (isRussian() ? 'Старые котировки' : 'Stale quotes')
              : (q.missing.length ? (isRussian() ? 'Не все цены найдены' : 'Missing quotes')
                : (q.ages.length ? (isRussian() ? 'Цены получены' : 'Quotes loaded')
                  : (isRussian() ? 'Нет цен' : 'No quotes')));
          }

          async function refreshQuotes() {
            const recipe = selectedRecipe();
            if (!recipe) return;
            const ids = Array.from(new Set([recipe.id].concat(recipe.ingredients.map(i => i.id))));
            const buyCity = byId('buyCity').value;
            const sellCity = byId('sellCity').value;
            const cities = Array.from(new Set([buyCity, sellCity]));
            const host = byId('server').value;
            const encodedIds = ids.map(id => encodeURIComponent(id).replace(/%40/gi, '@')).join(',');
            const url = 'https://' + host + '.albion-online-data.com/api/v2/stats/prices/'
              + encodedIds + '.json?locations=' + encodeURIComponent(cities.join(',')) + '&qualities=1';
            const ru = isRussian();
            const refreshButton = byId('refresh');
            refreshButton.disabled = true;
            byId('apiStatus').textContent = ru ? 'Запрашиваю котировки AODP…' : 'Requesting AODP market quotes…';
            try {
              const response = await fetch(url, { method: 'GET', cache: 'no-store' });
              if (!response.ok) throw new Error('HTTP ' + response.status);
              const data = await response.json();
              if (!Array.isArray(data)) throw new Error('Invalid API response');
              ids.forEach(id => cities.forEach(city => { delete prices[id + '|' + city]; }));
              let accepted = 0;
              data.forEach(row => {
                if (!row || !row.item_id || !row.city || !ids.includes(row.item_id) || !cities.includes(row.city)) return;
                prices[row.item_id + '|' + row.city] = row;
                accepted++;
              });
              localStorage.setItem('albionPrices', JSON.stringify(prices));
              localStorage.setItem('albionStamp', new Date().toISOString());
              render();
              const valid = data.filter(row => row && (
                Number(row.sell_price_min || 0) > 0 || Number(row.buy_price_max || 0) > 0
              )).length;
              const prefix = (ru ? 'AODP ответил: ' : 'AODP response: ')
                + accepted + ' ' + (ru ? 'строк, рабочих котировок: ' : 'rows, usable quotes: ') + valid + '.';
              updateQuoteStatus(prefix);
            } catch (error) {
              render();
              byId('apiStatus').textContent = (ru ? 'Ошибка загрузки AODP: ' : 'AODP request failed: ')
                + error.message + (ru ? '. Проверь интернет и повтори запрос.' : '. Check internet and retry.');
              byId('priceStamp').textContent = ru ? 'Ошибка API' : 'API error';
            } finally {
              refreshButton.disabled = false;
            }
          }

          function scheduleRefresh() {
            window.clearTimeout(requestTimer);
            requestTimer = window.setTimeout(refreshQuotes, 900);
          }

          const refreshButton = byId('refresh');
          if (refreshButton) refreshButton.onclick = refreshQuotes;
          ['item', 'server', 'buyCity', 'sellCity', 'buyMode', 'saleMode', 'category'].forEach(id => {
            const el = byId(id);
            if (el) el.addEventListener('change', function () {
              scheduleRefresh();
              window.setTimeout(function () { updateQuoteStatus(''); }, 1000);
            });
          });
          // Rebind existing controls to the enhanced renderer (their original handlers hold the old function).
          ['item', 'cycles', 'focus', 'craftCity', 'buyCity', 'sellCity', 'saleMode', 'buyMode', 'premium', 'daily', 'extraBonus']
            .forEach(id => {
              const el = byId(id);
              if (el) el.addEventListener('change', function () { render(); });
            });


          // Initial calculator render and quote refresh stay inside the calculator scope.
          populateEnchantments();
          render();
          window.setTimeout(refreshQuotes, 1200);
          }
          // PvP killboard tab: player lookup, kills/deaths, detailed event reports and market estimates.
          (function installKillboard() {
            if (byId('killboardTab')) return;
            const style = document.createElement('style');
            style.textContent = `
              #killboardTab{border:1px solid #33445d;border-radius:22px;padding:18px;margin:18px 0;background:#111d30;color:#e8eef8}
              #killboardTab .kb-row{display:flex;gap:8px;flex-wrap:wrap;margin:10px 0}
              #killboardTab input,#killboardTab select{background:#0b1423;color:#eef4ff;border:1px solid #40516a;border-radius:12px;padding:12px;min-width:0;flex:1}
              #killboardTab button{background:#e9b64e;color:#172235;border:0;border-radius:12px;padding:12px 16px;font-weight:700}
              #killboardTab button:disabled{opacity:.5}
              #killboardTab .kb-event{border-top:1px solid #33445d;padding:13px 0}
              #killboardTab .kb-muted{color:#a8b5c8;font-size:13px}
              #killboardTab .kb-grid{display:grid;grid-template-columns:1fr 1fr;gap:8px}
              #killboardTab .kb-item{display:flex;align-items:center;gap:8px;background:#0b1423;padding:7px;border-radius:10px;margin:5px 0;min-width:0}
              #killboardTab .kb-item img{width:42px;height:42px;object-fit:contain}
              #killboardTab .kb-item span{overflow-wrap:anywhere;font-size:12px}
              #killboardTab details{margin-top:8px}
              #killboardTab .kb-tabs{display:flex;gap:8px}
              #killboardTab .kb-tabs button{flex:1}
              #killboardTab .kb-tabs button.active{background:#f2cc78}
            `;
            document.head.appendChild(style);
             const glass=document.createElement('style'); glass.textContent='body{background:radial-gradient(ellipse at 15% 0%,#263e61,#101827 48%,#080d16)!important}#albionTopTabs{background:rgba(230,240,255,.09)!important;backdrop-filter:blur(28px) saturate(180%);-webkit-backdrop-filter:blur(28px) saturate(180%);border:1px solid rgba(255,255,255,.18)}#albionTopTabs button,#killboardTab button{border:1px solid rgba(255,255,255,.22)!important;border-radius:16px!important;background:linear-gradient(145deg,rgba(255,255,255,.22),rgba(255,255,255,.07))!important;color:#f4f7ff!important;backdrop-filter:blur(18px)}#killboardTab{border:1px solid rgba(255,255,255,.2)!important;border-radius:28px!important;background:linear-gradient(145deg,rgba(255,255,255,.16),rgba(255,255,255,.045))!important;backdrop-filter:blur(30px) saturate(160%);-webkit-backdrop-filter:blur(30px) saturate(160%)}#killboardTab input,#killboardTab select{background:rgba(5,12,24,.38)!important;border:1px solid rgba(255,255,255,.2)!important;border-radius:16px!important;color:#f7f9ff!important}#killboardTab .kb-event,#killboardTab .kb-item{background:rgba(255,255,255,.055);border:1px solid rgba(255,255,255,.1);border-radius:18px;padding:13px;margin:9px 0}#killboardTab .kb-muted{color:rgba(235,242,255,.68)}'; document.head.appendChild(glass);
            const root = document.createElement('section');
            root.id = 'killboardTab';
            root.innerHTML = `
              <h2 style="margin:0 0 8px;color:#e9bd62">⚔ КИЛЛБОРД / PVP</h2>
              <div class="kb-muted">Персональные убийства, смерти и оценка стоимости предметов</div>
              <div class="kb-row">
                <select id="kbServer"><option value="europe">Europe</option><option value="west">West</option><option value="east">East</option></select>
                <input id="kbPlayer" placeholder="Имя персонажа">
                <button id="kbSearch">Найти</button>
              </div>
              <div id="kbMatches" class="kb-muted"></div>
              <div id="kbChosen" class="kb-muted"></div><label class="kb-muted" style="display:flex;gap:8px;align-items:center;margin:10px 0"><input id="kbNotify" type="checkbox" style="flex:0;width:auto"> Уведомлять об убийствах и смертях (проверка примерно раз в 15 минут)</label>
              <div class="kb-tabs">
                <button id="kbKills" class="active">Убийства</button>
                <button id="kbDeaths">Смерти</button>
                <button id="kbReload">Обновить</button>
              </div>
              <div id="kbStatus" class="kb-muted" style="margin:10px 0">Выбери сервер и персонажа.</div>
              <div id="kbEvents"></div>
            `;
            const host = document.querySelector('main') || document.querySelector('.container') || document.body;
            host.appendChild(root);
            const nav = document.createElement('div');
            nav.id = 'albionTopTabs';
            nav.style.cssText = 'display:none!important;visibility:hidden!important;';
            nav.innerHTML = '<button id="albionCraftTab" type="button" style="flex:1;min-width:0;padding:13px 5px;border-radius:11px;background:#d9ad55;color:#172033;border:1px solid #f0cc7d;font-weight:800;font-size:12px">Калькулятор</button><button id="albionPvpTab" type="button" style="flex:1;min-width:0;padding:13px 5px;border-radius:11px;background:#26364f;color:#fff;border:1px solid #52617a;font-weight:800;font-size:12px">Киллборд</button><button id="albionImageTab" type="button" style="flex:1;min-width:0;padding:13px 5px;border-radius:11px;background:#26364f;color:#fff;border:1px solid #52617a;font-weight:800;font-size:12px">Картинка</button>';
            document.body.insertBefore(nav, document.body.firstChild); document.body.style.paddingBottom='16px';
            const originalChildren = Array.from(host.children).filter(el => el !== root && el !== nav);
            const imagePage = document.createElement('section');
            imagePage.id = 'albionRandomImagePage';
            imagePage.style.cssText = 'display:none;max-width:900px;margin:18px auto;padding:16px;color:#eef3ff';
            imagePage.innerHTML = `<div style="display:flex;justify-content:space-between;align-items:center;gap:12px;margin-bottom:14px"><h2 style="margin:0">Случайный контент</h2><button id="albionRandomRefresh">Найти</button></div><label for="albionImageLevel" style="display:block;margin:18px 0 8px">Уровень: <b id="albionImageLevelText">Лайт</b></label><input id="albionImageLevel" type="range" min="0" max="2" step="1" value="0" style="width:100%;accent-color:#e9bd62"><div style="display:flex;justify-content:space-between;gap:8px;font-size:12px;color:#aab8cc"><span>Обычный поиск</span><span>18+</span><span>Tor / Deep Web</span></div><label style="display:flex;gap:10px;align-items:center;margin:16px 0;color:#dce5f4"><input id="albionAgeCheck" type="checkbox" style="width:20px;height:20px"> Мне исполнилось 18 лет</label><div id="albionMediaControls" style="display:none;margin:14px 0;padding:14px;border:1px solid rgba(255,255,255,.16);border-radius:16px;background:rgba(255,255,255,.06)"><div style="font-weight:700;margin-bottom:10px">Настройки 18+</div><div style="display:grid;grid-template-columns:1fr 1fr;gap:10px">
<label style="display:block">Внешность / раса<select id="albionRace" style="display:block;width:100%;margin-top:6px;padding:11px;border-radius:10px;background:#17243a;color:#fff"><option value="any ethnicity">Любая / случайная</option><option value="European appearance">Европейская</option><option value="East Asian appearance">Восточноазиатская</option><option value="South Asian appearance">Южноазиатская</option><option value="African appearance">Африканская</option><option value="Latina appearance">Латиноамериканская</option><option value="Middle Eastern appearance">Ближневосточная</option><option value="Southeast Asian appearance">Юго-восточноазиатская</option><option value="mixed-heritage appearance">Смешанная внешность</option></select></label>
<label style="display:block">Возраст<select id="albionAge" style="display:block;width:100%;margin-top:6px;padding:11px;border-radius:10px;background:#17243a;color:#fff"><option value="adult woman aged 21 or older, any adult age">Любой 21+</option><option value="21-25 years old adult">21–25</option><option value="26-30 years old adult">26–30</option><option value="31-35 years old adult">31–35</option><option value="36-40 years old adult">36–40</option><option value="41-45 years old adult">41–45</option><option value="46-50 years old adult">46–50</option><option value="51+ years old adult">51+</option></select></label>
<label style="display:block">Поза / близость<select id="albionSexPose" style="display:block;width:100%;margin-top:6px;padding:11px;border-radius:10px;background:#17243a;color:#fff"><option value="any consensual adult sex position">Любая / случайная</option><option value="missionary sex position, consenting adults">Миссионерская</option><option value="doggy style sex position, consenting adults">Догги-стайл</option><option value="cowgirl sex position, consenting adults">Наездница</option><option value="reverse cowgirl sex position, consenting adults">Обратная наездница</option><option value="spooning sex position, consenting adults">Ложки</option><option value="standing sex position, consenting adults">Стоя</option><option value="side-by-side sex position, consenting adults">На боку</option><option value="oral sex position, consenting adults">Оральная</option><option value="sixty nine position, consenting adults">69</option></select></label>
<label style="display:block">Размер груди<select id="albionBreastSize" style="display:block;width:100%;margin-top:6px;padding:11px;border-radius:10px;background:#17243a;color:#fff"><option value="any natural breast size">Любой размер</option><option value="small natural breasts">Небольшая</option><option value="medium natural breasts">Средняя</option><option value="large breasts">Большая</option><option value="very large breasts">Очень большая</option></select></label></div>
<button type="button" id="albionOpenAdultSearch" style="width:100%;margin:10px 0;padding:14px;border-radius:12px;background:#d9ad55;color:#172033;font-weight:800">Открыть поиск на выбранном сайте</button><div style="margin:14px 0 8px;font-weight:700">Каталог моделей · сортировка по популярности</div>
<div style="display:grid;grid-template-columns:1fr 1fr;gap:10px">
<label style="display:block">Поиск по имени<input id="albionModelSearch" type="search" placeholder="Имя модели" style="display:block;width:100%;margin-top:6px;padding:11px;border-radius:10px;background:#17243a;color:#fff;box-sizing:border-box"></label>
<label style="display:block">Каталог<select id="albionModelCountry" style="display:block;width:100%;margin-top:6px;padding:11px;border-radius:10px;background:#17243a;color:#fff"><option value="">Все модели NudeVista</option></select></label>
<label style="display:block;grid-column:1/-1">Модель<select id="albionModelSelect" style="display:block;width:100%;margin-top:6px;padding:11px;border-radius:10px;background:#17243a;color:#fff"><option value="__random__">Случайная модель</option></select></label>
<button type="button" id="albionRandomModel" style="grid-column:1/-1">🎲 Выбрать случайную модель</button>
<div id="albionModelInfo" style="grid-column:1/-1;font-size:12px;color:#aab8cc">Модель будет выбрана случайно при каждом поиске.</div>
<label style="display:block;grid-column:1/-1">Сайт-источник<select id="albionAdultSource" style="display:block;width:100%;margin-top:6px;padding:11px;border-radius:10px;background:#17243a;color:#fff">
<option value="nudevista.com">NudeVista</option>
</select></label>
</div>
<div style="margin:14px 0 8px;font-weight:600">Формат</div><div style="display:flex;gap:8px"><button type="button" class="albionMediaMode active" data-mode="image" style="flex:1">Фото</button><button type="button" class="albionMediaMode" data-mode="gif" style="flex:1">GIF</button><button type="button" class="albionMediaMode" data-mode="video" style="flex:1">Видео</button></div><div style="font-size:12px;color:#aab8cc;margin-top:10px">Показывается один случайный результат прямо в этой вкладке.</div></div><div id="albionTorControls" style="display:none;margin:14px 0;padding:14px;border:1px solid rgba(140,110,220,.45);border-radius:16px;background:rgba(80,60,130,.14)"><div style="font-weight:700;margin-bottom:8px">Tor / Deep Web</div><p style="font-size:12px;color:#c5c3dc;margin:0 0 10px">Откроет введённый публичный .onion-адрес во внешнем Tor Browser. Сам Albion Craft не подключается к Tor напрямую.</p><input id="albionOnionUrl" type="url" placeholder="https://адрес.onion/" style="width:100%;box-sizing:border-box;padding:12px;border-radius:10px;background:#17243a;color:#fff;border:1px solid #52617a"><button id="albionOpenTor" style="width:100%;margin-top:10px">Открыть в Tor Browser</button><div id="albionTorStatus" style="font-size:12px;color:#c5c3dc;margin-top:8px">Установи официальный Tor Browser для Android.</div></div><div id="albionRandomStatus" role="status" style="color:#aab8cc;margin:14px 0">Выбери уровень и нажми «Найти».</div><div style="margin:10px 0 14px;padding:12px;border-radius:12px;background:rgba(255,255,255,.06);border:1px solid rgba(255,255,255,.12)"><div style="font-size:12px;color:#aab8cc;margin-bottom:6px">Поисковый запрос</div><div id="albionGeneratedQuery" style="font-size:14px;line-height:1.45;overflow-wrap:anywhere;color:#eef3ff">Появится после нажатия «Найти»</div></div><button id="albionOpenSource" style="display:none;margin:8px 0;padding:10px 14px">Открыть источник</button><div id="albionPhotoFrame" style="width:100%;min-height:260px;display:flex;align-items:center;justify-content:center;background:rgba(0,0,0,.18);border:1px solid rgba(255,255,255,.12);border-radius:18px;overflow:hidden"><img id="albionRandomImage" alt="Случайный контент" referrerpolicy="no-referrer" style="display:none;width:100%;height:auto;max-height:78vh;object-fit:contain"><iframe id="albionRandomVideo" allow="autoplay; encrypted-media; picture-in-picture; fullscreen" allowfullscreen referrerpolicy="strict-origin-when-cross-origin" style="display:none;width:100%;aspect-ratio:16/9;border:0"></iframe><video id="albionRandomClip" playsinline muted loop controls style="display:none;width:100%;max-height:78vh;background:#000"></video></div><div id="albionAdultModal" style="display:none;position:fixed;inset:0;z-index:99999;background:rgba(0,0,0,.82);align-items:center;justify-content:center;padding:22px"><div style="width:100%;max-width:420px;background:#17243a;border:1px solid rgba(255,255,255,.2);border-radius:22px;padding:22px;box-shadow:0 20px 60px #000"><h2 style="margin:0 0 12px">Раздел 18+</h2><p style="color:#c2ccda">Подтверди, что тебе исполнилось 18 лет. Здесь доступны только легальные материалы с совершеннолетними участниками.</p><div style="display:flex;gap:10px;margin-top:20px"><button id="albionAdultCancel" style="flex:1">Отмена</button><button id="albionAdultConfirm" style="flex:1">Мне 18+</button></div></div></div><div style="font-size:11px;color:#8998ad;margin-top:10px">Для GIF используется поиск анимированных изображений, для видео — видеорезультаты Google. Доступность зависит от источника и сети.</div></section>`;
            document.body.appendChild(imagePage);
            const imageButton=imagePage.querySelector('#albionRandomRefresh');
            const imageEl=imagePage.querySelector('#albionRandomImage');
            const videoEl=imagePage.querySelector('#albionRandomVideo');
            const clipEl=imagePage.querySelector('#albionRandomClip');
            const imageStatus=imagePage.querySelector('#albionRandomStatus');
            const imageLevel=imagePage.querySelector('#albionImageLevel');
            const imageLevelText=imagePage.querySelector('#albionImageLevelText');
            const ageCheck=imagePage.querySelector('#albionAgeCheck');
            const adultModal=imagePage.querySelector('#albionAdultModal');
            const adultControls=imagePage.querySelector('#albionMediaControls');
            const raceSelect=imagePage.querySelector('#albionRace');
            const ageSelect=imagePage.querySelector('#albionAge');
            const poseSelect=imagePage.querySelector('#albionSexPose');
            const breastSelect=imagePage.querySelector('#albionBreastSize');
            const performerSearch=imagePage.querySelector('#albionModelSearch');
            const performerCountry=imagePage.querySelector('#albionModelCountry');
            const performerSelect=imagePage.querySelector('#albionModelSelect');
            const performerInfo=imagePage.querySelector('#albionModelInfo');
            const randomPerformerButton=imagePage.querySelector('#albionRandomModel');
            const adultSource=imagePage.querySelector('#albionAdultSource');
            const torControls=imagePage.querySelector('#albionTorControls');
            const onionUrl=imagePage.querySelector('#albionOnionUrl');
            const torStatus=imagePage.querySelector('#albionTorStatus');
            const openTorButton=imagePage.querySelector('#albionOpenTor');
            const openSourceButton=imagePage.querySelector('#albionOpenSource');
            const openAdultSearchButton=imagePage.querySelector('#albionOpenAdultSearch');
            let lastExternalUrl='';
            let mediaMode='image',imageRequest=0,imageTimeout=null,adultAllowed=false;

            const imageThemes=[
              {name:'Обычный поиск',query:'random landscape wildlife photography'},
              {name:'18+',query:''},
              {name:'Tor / Deep Web',query:''}
            ];
            const randomFrom=a=>a[Math.floor(Math.random()*a.length)];
            const makeDictionary=(a,b,c)=>{const out=[];for(const x of a)for(const y of b)for(const z of c){out.push(x+' '+y+' '+z);if(out.length===1000)return out;}return out;};
            // Восемь независимых словарей по 1 000 уникальных комбинаций.
            const raceDictionary=makeDictionary(['European','East Asian','South Asian','African','Latina','Middle Eastern','Mediterranean','Southeast Asian','mixed-heritage','Central Asian'],['appearance','features','heritage','look','complexion','facial features','natural features','editorial look','distinctive features','classic features'],['adult woman','adult model','glamour model','fashion model','portrait subject','adult performer','editorial model','beauty model','photographic subject','adult character']);
            const ageDictionary=makeDictionary(['21','22','24','26','28','30','32','35','38','42'],['year old','years old','year-old','years-of-age','year-old adult','years-old adult','aged','adult aged','mature adult aged','adult, age'],['adult woman','adult model','adult subject','adult performer','adult character','fashion model','glamour model','portrait model','professional model','clearly adult']);
            const poseDictionary=makeDictionary(['intimate embrace','passionate kissing','sensual close embrace','reclining together','standing face to face','seated intimate pose','lying side by side','over-the-shoulder pose','romantic embrace','sensual fashion pose'],['consensual adult couple','two consenting adults','adult partners','adult models','romantic adult partners','fully clothed adult models','tasteful adult intimacy','non-explicit adult scene','adult glamour editorial','cinematic adult portrait'],['front view','side view','three-quarter view','full-body framing','waist-up framing','natural posture','cinematic composition','editorial composition','soft natural pose','looking toward camera']);
            const environmentDictionary=makeDictionary(['luxury hotel suite','modern loft','sunlit bedroom','dark velvet boudoir','professional photo studio','seaside villa','rooftop at sunset','minimalist apartment','warm candlelit room','cinematic backstage'],['soft window light','golden-hour light','warm ambient light','dramatic studio light','neon accent light','natural morning light','candlelit glow','softbox lighting','moody blue light','cinematic rim light'],['luxury interior','editorial photo set','romantic atmosphere','fashion campaign setting','clean backdrop','cinematic scene','private portrait setting','magazine location','fine-art photo setting','professional photoshoot']);
            const bodyDictionary=makeDictionary(['slim','athletic','curvy','plus-size','petite','tall','muscular','softly toned','hourglass','average'],['natural proportions','balanced proportions','defined silhouette','soft silhouette','strong posture','graceful silhouette','fit appearance','full figure','lean figure','voluptuous figure'],['adult body type','adult model physique','natural adult figure','glamour model physique','fashion model figure','realistic proportions','editorial silhouette','photographic figure','healthy adult build','natural body shape']);
            const hairDictionary=makeDictionary(['long','shoulder-length','short','chin-length','waist-length','cropped','medium-length','very long','layered','asymmetrical'],['black','dark brown','chestnut','blonde','platinum blonde','auburn','red','silver','copper','dark brown with highlights'],['straight hairstyle','loose waves','natural curls','soft curls','braided hairstyle','sleek bob','messy bun','high ponytail','pixie cut','layered hairstyle']);
            const breastShapeDictionary=makeDictionary(['natural','rounded','teardrop','wide-set','close-set','asymmetric','projected','shallow','full','soft'],['balanced shape','gentle slope','natural contour','subtle cleavage','wide spacing','close spacing','soft contour','rounded contour','natural profile','proportional shape'],['adult anatomy','natural appearance','realistic anatomy','non-augmented appearance','glamour photography styling','editorial portrait styling','natural body proportions','realistic body shape','adult model appearance','tasteful boudoir styling']);
            const breastSizeDictionary=makeDictionary(['small','medium','full','large','very full','petite','moderately full','naturally full','subtle','prominent'],['natural bust','adult bust','proportional bust','balanced bust','soft silhouette','curvy silhouette','glamour silhouette','natural proportions','realistic proportions','editorial styling'],['adult woman','adult model','adult portrait subject','glamour model','fashion model','boudoir model','professional model','adult character','editorial subject','clearly adult']);
            // Популярные модели из открытого каталога NudeVista (/models/).
            // Позиции соответствуют текущему списку Popular models на сайте.
            const adultPerformers=[
              {name:'Linny Mae',source:'NudeVista',rank:1},
              {name:'Betsy Blue',source:'NudeVista',rank:2},
              {name:'Cory Chase',source:'NudeVista',rank:3},
              {name:'Phoenix Marie',source:'NudeVista',rank:4},
              {name:'Lisa Ann',source:'NudeVista',rank:5},
              {name:'Charli Hope',source:'NudeVista',rank:6},
              {name:'Adriana Chechik',source:'NudeVista',rank:7},
              {name:'Cherie Deville',source:'NudeVista',rank:8},
              {name:'Ava Addams',source:'NudeVista',rank:9}
            ];
            const getFilteredPerformers=()=>{
              const q=(performerSearch.value||'').trim().toLowerCase();
              const country=performerCountry.value;
              return adultPerformers.filter(p=>(!q||p.name.toLowerCase().includes(q)))
                .sort((a,b)=>(a.rank||999)-(b.rank||999)||a.name.localeCompare(b.name));
            };
            const renderPerformerOptions=()=>{
              const previous=performerSelect.value||'__random__';
              const list=getFilteredPerformers();
              performerSelect.innerHTML='<option value="__random__">Случайная модель</option>'+
                list.map(p=>'<option value="'+p.name.replace(/&/g,'&amp;').replace(/"/g,'&quot;')+'">'+p.name+' · NudeVista #'+p.rank+'</option>').join('');
              performerSelect.value=list.some(p=>p.name===previous)?previous:'__random__';
              const selected=list.find(p=>p.name===performerSelect.value);
              performerInfo.textContent=selected
                ? selected.name+' · NudeVista, популярность #'+selected.rank
                : 'Случайная модель будет выбрана из текущего списка.';
            };
            renderPerformerOptions();
            performerSearch.oninput=renderPerformerOptions;
            performerCountry.onchange=renderPerformerOptions;
            performerSelect.onchange=renderPerformerOptions;
            randomPerformerButton.onclick=()=>{
              const list=getFilteredPerformers();
              if(!list.length){performerInfo.textContent='По этому фильтру моделей нет.';return;}
              const p=list[Math.floor(Math.random()*list.length)];
              performerSelect.value=p.name;
              performerInfo.textContent='Выбрана случайно: '+p.name+' · NudeVista #'+p.rank;
            };
            const generatedQuery=imagePage.querySelector('#albionGeneratedQuery');
            const setMediaMode=mode=>{
              mediaMode=mode;
              imagePage.querySelectorAll('.albionMediaMode').forEach(b=>{b.style.background=b.dataset.mode===mode?'#d9ad55':'#27364d';b.style.color=b.dataset.mode===mode?'#172033':'#fff';});
            };
            imagePage.querySelectorAll('.albionMediaMode').forEach(b=>b.onclick=()=>setMediaMode(b.dataset.mode));
            ageCheck.onchange=()=>{
              if(ageCheck.checked&&!adultAllowed){adultModal.style.display='flex';}
              else if(!ageCheck.checked){
                adultAllowed=false;adultControls.style.display='none';torControls.style.display='none';
                imageLevel.value='0';imageLevelText.textContent=imageThemes[0].name;
              }
            };
            imagePage.querySelector('#albionAdultCancel').onclick=()=>{adultModal.style.display='none';ageCheck.checked=false;adultAllowed=false;adultControls.style.display='none';torControls.style.display='none';imageLevel.value='0';imageLevelText.textContent=imageThemes[0].name;};
            imagePage.querySelector('#albionAdultConfirm').onclick=()=>{adultModal.style.display='none';adultAllowed=true;adultControls.style.display='block';torControls.style.display='none';imageLevel.value='1';imageLevelText.textContent='18+';};
            imageLevel.oninput=()=>{
              const n=Number(imageLevel.value);
              if(n>=1&&!adultAllowed){
                imageLevel.value='0';imageLevelText.textContent=imageThemes[0].name;
                adultControls.style.display='none';torControls.style.display='none';
                imageStatus.textContent='Для уровней 18+ и Tor подтверди возраст.';adultModal.style.display='flex';ageCheck.checked=true;return;
              }
              imageLevelText.textContent=imageThemes[n].name;
              adultControls.style.display=(n===1&&adultAllowed)?'block':'none';
              torControls.style.display=(n===2&&adultAllowed)?'block':'none';
            };

            const adultSearchDictionary=[
              'adult woman','adult couple','blonde adult model','brunette adult model','redhead adult model',
              'mature adult model','glamour model','romantic couple','bedroom photoshoot','fashion lingerie',
              'curvy adult model','athletic adult model','natural look','tattooed adult model','heels and stockings',
              'boudoir photography','professional adult model','solo portrait','cinematic glamour'
            ];
            const makeAdultSearchQuery=()=>{
              const pool=[...adultSearchDictionary];
              const count=2+Math.floor(Math.random()*2);
              const words=[];
              while(words.length<count&&pool.length){
                const index=Math.floor(Math.random()*pool.length);
                words.push(pool.splice(index,1)[0].trim());
              }
              const filtered=getFilteredPerformers();
              const selected=performerSelect.value;
              let performer='';
              if(selected&&selected!=='__random__') performer=selected;
              else if(filtered.length) performer=filtered[Math.floor(Math.random()*filtered.length)].name;
              const chosen=[raceSelect.value,ageSelect.value,poseSelect.value,breastSelect.value]
                .filter(Boolean).map(x=>String(x).trim()).filter(Boolean);
              return [...chosen,performer,...words].filter(Boolean).join(' ');
            };
            openTorButton.onclick=()=>{
              const raw=(onionUrl.value||'').trim();
              try{
                const u=new URL(raw);
                if(u.protocol!=='https:'||!u.hostname.toLowerCase().endsWith('.onion')){
                  torStatus.textContent='Нужен HTTPS-адрес публичного .onion-сайта.';
                  return;
                }
                torStatus.textContent='Передаю адрес во внешний Tor Browser…';
                if(window.AlbionBridge&&window.AlbionBridge.openTorUrl)window.AlbionBridge.openTorUrl(raw);
                else torStatus.textContent='Открытие Tor недоступно в этой сборке.';
              }catch(e){torStatus.textContent='Введи полный адрес вида https://адрес.onion/';}
            };
            window.__albionTorStatus=message=>{torStatus.textContent=String(message||'');};
            window.__albionGoogleImageResult=(url,requestId)=>{
              if(requestId!==imageRequest)return;
              if(imageTimeout)clearTimeout(imageTimeout);
              if(!url){imageStatus.textContent='Источник не вернул подходящий файл. Проверь сеть или выбери другой сайт.';return;}
              if(mediaMode==='video'){
                const match=url.match(/(?:youtube\.com\/watch\?v=|youtu\.be\/)([\w-]{6,})/);
                if(match){
                  videoEl.src='https://www.youtube-nocookie.com/embed/'+match[1]+'?playsinline=1&rel=0';
                  videoEl.style.display='block';
                  imageStatus.textContent='Видео найдено · нажми Play';
                }else{
                  lastExternalUrl=url;
                  openSourceButton.style.display='inline-flex';
                  imageStatus.textContent='Найдено видео или страница источника. Нажми «Открыть источник».';
                }
              }else if(mediaMode==='gif' && /\.(mp4|webm)([?#]|$)/i.test(url)){
                clipEl.onerror=()=>{if(requestId===imageRequest)imageStatus.textContent='Файл-анимация не загрузился. Попробуй другой источник.';};
                clipEl.onloadeddata=()=>{if(requestId===imageRequest)imageStatus.textContent='Анимация загружена';};
                clipEl.src=url;clipEl.loop=true;clipEl.muted=true;clipEl.autoplay=true;clipEl.controls=true;clipEl.playsInline=true;
                clipEl.style.display='block';clipEl.load();
                clipEl.play().then(()=>{if(requestId===imageRequest)imageStatus.textContent='Анимация воспроизводится';}).catch(()=>{if(requestId===imageRequest)imageStatus.textContent='Нажми Play для запуска анимации';});
              }else if(mediaMode==='gif' && !/\.(gif|webp)([?#]|$)/i.test(url)){
                lastExternalUrl=url;
                openSourceButton.style.display='inline-flex';
                imageStatus.textContent='Найден каталог GIF. Нажми «Открыть источник», чтобы посмотреть анимации.';
              }else{
                imageEl.onload=()=>{if(requestId===imageRequest)imageStatus.textContent=(mediaMode==='gif'?'GIF загружен':'Фото загружено')+' · источник: '+(adultSource.value||'поиск');};
                imageEl.onerror=()=>{if(requestId===imageRequest)imageStatus.textContent='Прямая ссылка не загрузилась. Нажми «Найти» для другого результата.';};
                imageEl.src=url;imageEl.style.display='block';
              }
            };
            openSourceButton.onclick=()=>{
              if(lastExternalUrl&&window.AlbionBridge&&window.AlbionBridge.openExternalUrl)window.AlbionBridge.openExternalUrl(lastExternalUrl);
            };
            openAdultSearchButton.onclick=()=>{
              if(!adultAllowed){imageStatus.textContent='Сначала подтверди возраст 18+.';adultModal.style.display='flex';return;}
              const q=makeAdultSearchQuery();
              const encoded=encodeURIComponent(q);
              const domain='nudevista.com';
              const section=mediaMode==='video'?'t':'p';
              const url='https://www.nudevista.com/?q='+encoded+'&s='+section;
              generatedQuery.textContent=q;
              imageStatus.textContent='Открываю поиск на '+domain+'…';
              if(window.AlbionBridge&&window.AlbionBridge.openExternalUrl)window.AlbionBridge.openExternalUrl(url);
              else imageStatus.textContent='Не удалось открыть внешний браузер.';
            };
            imageButton.onclick=()=>{
              const request=++imageRequest,n=Number(imageLevel.value);
              if(n>=1&&!adultAllowed){imageStatus.textContent='Подтверди возраст 18+.';adultModal.style.display='flex';return;}
              if(n===2){imageStatus.textContent='Для Tor введи публичный .onion-адрес в отдельном поле и нажми кнопку Tor.';torControls.style.display='block';adultControls.style.display='none';return;}
              const query=n===1?makeAdultSearchQuery():(imageThemes[n]||imageThemes[0]).query;
              const searchMode=n===1?mediaMode:'image';
              const searchQuery=n===1?('ALBION_ADULT|'+adultSource.value+'|'+query):query;
              imageEl.style.display='none';videoEl.style.display='none';videoEl.src='about:blank';
              clipEl.pause();clipEl.removeAttribute('src');clipEl.load();clipEl.style.display='none';
              openSourceButton.style.display='none';lastExternalUrl='';imageEl.removeAttribute('src');
              generatedQuery.textContent=query;
              imageStatus.textContent=n===1?'Открываю поиск NudeVista…':'Ищу изображения в Bing…';
              if(imageTimeout)clearTimeout(imageTimeout);
              imageTimeout=setTimeout(()=>{if(request===imageRequest)imageStatus.textContent='Источник не ответил за 30 секунд. Попробуй ещё раз или выбери другой сайт.';},30000);
              if(window.AlbionBridge&&window.AlbionBridge.searchGoogleImage)window.AlbionBridge.searchGoogleImage(searchQuery,searchMode,request);
              else imageStatus.textContent='Поиск недоступен в этой сборке.';
            };
            setMediaMode('image');
            const showPage = page => {
              originalChildren.forEach(el => el.style.display = page === 'craft' ? '' : 'none');
              root.style.display = page === 'pvp' ? '' : 'none';
              imagePage.style.display = page === 'image' ? 'block' : 'none';
              const tabs = [
                ['#albionCraftTab','craft'],['#albionPvpTab','pvp'],['#albionImageTab','image']
              ];
              tabs.forEach(([selector,key])=>{
                const button=nav.querySelector(selector),active=page===key;
                button.style.background=active?'#d9ad55':'#26364f';
                button.style.color=active?'#172033':'#fff';
                button.style.borderColor=active?'#f0cc7d':'#52617a';
                button.style.opacity='1';
              });
            };
            nav.querySelector('#albionCraftTab').onclick = () => showPage('craft');
            nav.querySelector('#albionPvpTab').onclick = () => showPage('pvp');
            nav.querySelector('#albionImageTab').onclick = () => showPage('image');
            window.__albionShowPage = showPage;
            const pendingPage = window.__albionPendingPage;
            showPage(pendingPage === 'pvp' || pendingPage === 'image' ? pendingPage : 'craft');
            window.__albionPendingPage = null;
            const $ = id => root.querySelector('#' + id);
            const gameHosts = {
              europe:'https://gameinfo-ams.albiononline.com/api/gameinfo',
              west:'https://gameinfo.albiononline.com/api/gameinfo',
              east:'https://gameinfo-sgp.albiononline.com/api/gameinfo'
            };
            let player = null, mode = 'kills', events = [];
            try {
              const saved = JSON.parse(localStorage.getItem('albionKbPlayer') || 'null');
              if (saved) { player=saved; $('kbServer').value=saved.server||'europe'; $('kbPlayer').value=saved.name||''; }
              $('kbNotify').checked=localStorage.getItem('albionKbNotify')==='1';
            } catch (_) {}
            const esc = v => String(v == null ? '' : v).replace(/[&<>"']/g, c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
            const api = () => gameHosts[$('kbServer').value] || gameHosts.europe;
            async function getJson(url) {
              const marker="/api/gameinfo", at=url.indexOf(marker);
              if(at>=0 && window.AlbionBridge) {
                const raw=window.AlbionBridge.gameInfo(url.slice(at+marker.length),$("kbServer").value);
                const data=JSON.parse(raw);
                if(data && data.error) throw new Error(data.error);
                return data;
              }
              const res=await fetch(url,{cache:"no-store"});
              if(!res.ok)throw new Error("HTTP "+res.status);
              return res.json();
            }
            $('kbSearch').onclick = async () => {
              const q=$('kbPlayer').value.trim();
              if(q.length<2){$('kbStatus').textContent='Введи минимум 2 символа.';return;}
              $('kbStatus').textContent='Ищу персонажа…'; $('kbMatches').innerHTML='';
              try {
                const list=await getJson(api()+'/search?q='+encodeURIComponent(q));
                // Gameinfo /search returns an object with separate players and guilds arrays (not a flat array).
                const rawPlayers=Array.isArray(list)?list:(Array.isArray(list.players)?list.players:(Array.isArray(list.Players)?list.Players:[]));
                const players=rawPlayers.filter(x=>x&&(x.Id||x.id||x.PlayerId||x.playerId));
                if(!players.length){$('kbStatus').textContent='Персонажи не найдены.';return;}
                $('kbMatches').innerHTML=players.slice(0,12).map((p,i)=>'<div class="kb-row"><button data-kb-p="'+i+'">'+esc(p.Name||p.name||'Без имени')+'</button><span class="kb-muted">'+esc(p.GuildName||'')+' '+esc(p.AllianceName||'')+'</span></div>').join('');
                $('kbMatches').querySelectorAll('[data-kb-p]').forEach(b=>b.onclick=()=>selectPlayer(players[+b.dataset.kbP]));
                $('kbStatus').textContent='Выбери нужного персонажа из списка.';
              } catch(e){$('kbStatus').textContent='Ошибка поиска: '+e.message;}
            };
            async function selectPlayer(p){
              player={id:p.Id||p.id||p.PlayerId||p.playerId,name:p.Name||p.name,server:$('kbServer').value};
              localStorage.setItem('albionKbPlayer',JSON.stringify(player));
              if(window.AlbionBridge) window.AlbionBridge.setPlayer(String(player.id),String(player.name),String(player.server));
              $('kbChosen').textContent='Персонаж: '+player.name+' · '+player.server;
              $('kbMatches').innerHTML='';
              await loadEvents();
            }
            function slots(equipment){
              if(!equipment||typeof equipment!=='object')return [];
              return Object.entries(equipment).filter(([k,v])=>v&&typeof v==='object'&&(v.Type||v.type||v.Count||v.count))
                .map(([slot,v])=>({slot,id:v.Type||v.type||'',count:Number(v.Count||v.count||1),quality:v.Quality||v.quality||0,ip:v.AverageItemPower||v.ItemPower||0}));
            }
            function person(p){
              if(!p)return '—';
              return esc(p.Name||p.name||'—')+' · IP '+esc(Math.round(Number(p.AverageItemPower||p.AverageItemPower||p.ItemPower||0)))+
                '<div class="kb-muted">'+esc(p.GuildName||'')+' '+esc(p.AllianceName||'')+'</div>';
            }
            async function itemValues(ids){
              const unique=[...new Set(ids.filter(Boolean))];
              if(!unique.length)return {};
              const region=$('kbServer').value;
              const host=(region==='west'?'west':region==='east'?'east':'europe')+'.albion-online-data.com';
              const map={};
              for(let i=0;i<unique.length;i+=80){
                const chunk=unique.slice(i,i+80);
                try{
                  const rows=window.AlbionBridge?JSON.parse(window.AlbionBridge.marketPrices(JSON.stringify(chunk),region)):await getJson('https://'+host+'/api/v2/stats/prices/'+chunk.map(encodeURIComponent).join(',')+'.json?qualities=1,2,3,4,5');
                  (Array.isArray(rows)?rows:[]).forEach(r=>{
                    const p=Number(r.sell_price_min||r.buy_price_max||0);
                    if(p>0 && (!map[r.item_id]||p<map[r.item_id]))map[r.item_id]=p;
                  });
                }catch(_){}
              }
              return map;
            }
            async function loadEvents(){
              if(!player)return;
              $('kbStatus').textContent='Загружаю '+(mode==='kills'?'убийства':'смерти')+'…';
              $('kbEvents').innerHTML='';
              try{
                const data=await getJson(api()+'/players/'+encodeURIComponent(player.id)+'/'+mode);
                events=Array.isArray(data)?data:[];
                if(!events.length){$('kbStatus').textContent='Событий не найдено. API может обновляться с задержкой.';return;}
                $('kbStatus').textContent='Получено событий: '+events.length+'. Открывай карточку для подробностей.';
                renderEvents();
              }catch(e){$('kbStatus').textContent='Не удалось загрузить события: '+e.message;}
            }
            function renderEvents(){
              $('kbEvents').innerHTML=events.map((ev,i)=>{
                const killer=ev.Killer||{}, victim=ev.Victim||{};
                const target=mode==='kills'?victim:killer;
                const when=ev.TimeStamp||ev.Timestamp||ev.time||'';
                return '<article class="kb-event"><b>'+(mode==='kills'?'☠ Убийство':'💀 Смерть')+'</b> · '+esc(when)+
                  '<div style="margin:6px 0">'+(mode==='kills'?'Жертва: ':'Убийца: ')+esc(target.Name||'—')+'</div>'+
                  '<div class="kb-muted">Слава: '+esc(ev.TotalVictimKillFame||ev.KillFame||0)+' · ID '+esc(ev.EventId||ev.id||'')+'</div>'+
                  '<button data-kb-event="'+i+'" style="margin-top:8px">Подробный отчёт</button><div id="kbDetail'+i+'"></div></article>';
              }).join('');
              $('kbEvents').querySelectorAll('[data-kb-event]').forEach(b=>b.onclick=()=>showDetail(+b.dataset.kbEvent));
            }
            async function showDetail(i){
              const ev=events[i], box=$('kbDetail'+i);
              if(box.dataset.loaded==='1'){box.dataset.loaded='0';box.innerHTML='';return;}
              box.innerHTML='<div class="kb-muted">Загружаю отчёт и оцениваю предметы…</div>';
              try{
                const id=ev.EventId||ev.id;
                let d=ev;
                if(id){try{d=await getJson(api()+'/events/'+encodeURIComponent(id));}catch(detailError){if(!ev.Victim||!ev.Killer)throw detailError;d=ev;}}
                const killer=d.Killer||{}, victim=d.Victim||{};
                if(!d || typeof d!=='object') throw new Error('API вернул пустой отчёт для этого события');
                const participants=Array.isArray(d.Participants)?d.Participants:(Array.isArray(d.GroupMembers)?d.GroupMembers:[]);
                const kItems=slots(killer.Equipment),vItems=slots(victim.Equipment);
                const safeInventory=a=>(Array.isArray(a)?a:[]).filter(x=>x&&typeof x==='object'&&(x.Type||x.type)).map(x=>({Type:x.Type||x.type,Count:Number(x.Count||x.count||1),Quality:x.Quality||x.quality||1}));
                const kInv=safeInventory(killer.Inventory),vInv=safeInventory(victim.Inventory);
                const all=kItems.concat(vItems).map(x=>x.id).concat(kInv.concat(vInv).map(x=>x.Type));
                const prices=await itemValues(all);
                const total=arr=>arr.reduce((sum,x)=>{if(!x)return sum;const id=x.id||x.Type||x.type||'';return sum+(prices[id]||0)*Number(x.count||x.Count||1);},0);
                const kValue=total(kItems),vValue=total(vItems),kBag=total(kInv),vBag=total(vInv);
                const itemHtml=arr=>arr.length?arr.filter(Boolean).map(x=>'<div class="kb-item"><img loading="lazy" src="https://render.albiononline.com/v1/item/'+encodeURIComponent(x.id||x.Type||x.type)+'?quality='+(x.quality||x.Quality||1)+'&size=64"><span>'+esc(x.slot||'Сумка')+' · '+esc(x.id||x.Type||x.type)+' ×'+esc(x.count||x.Count||1)+'<br>'+esc(prices[x.id||x.Type||x.type]?((prices[x.id||x.Type||x.type]*(x.count||x.Count||1)).toLocaleString('en-US')+' серебра'):'цена неизвестна')+'</span></div>').join(''):'<div class="kb-muted">Список предметов недоступен в ответе API.</div>';
                box.innerHTML='<div class="kb-grid"><div><b>Убийца</b><div>'+person(killer)+'</div><div class="kb-muted">Оценка экипировки: '+Math.round(kValue).toLocaleString('en-US')+'</div><div class="kb-muted">Сумка: '+Math.round(kBag).toLocaleString('en-US')+'</div></div><div><b>Жертва</b><div>'+person(victim)+'</div><div class="kb-muted">Оценка экипировки: '+Math.round(vValue).toLocaleString('en-US')+'</div><div class="kb-muted">Сумка: '+Math.round(vBag).toLocaleString('en-US')+'</div></div></div>'+
                  '<details open><summary>Экипировка убийцы</summary>'+itemHtml(kItems)+'</details><details><summary>Экипировка жертвы</summary>'+itemHtml(vItems)+'</details>'+
                  '<details><summary>Инвентарь убийцы</summary>'+itemHtml(kInv.map(x=>({id:x.Type||x.type,count:x.Count||x.count||1})))+'</details><details><summary>Инвентарь жертвы</summary>'+itemHtml(vInv.map(x=>({id:x.Type||x.type,count:x.Count||x.count||1})))+'</details>'+
                  '<details><summary>Участники / ассисты ('+participants.length+')</summary>'+participants.map(p=>'<div class="kb-event">'+person(p)+'<div class="kb-muted">IP: '+esc(Math.round(Number(p.AverageItemPower||0)))+'</div></div>').join('')+'</details>'+
                  '<div class="kb-muted">Оценка экипировки + сумки жертвы: '+Math.round(vValue+vBag).toLocaleString('en-US')+' серебра. Стоимость рассчитана по доступным рыночным котировкам; отсутствующие цены не включены.</div>';
                box.dataset.loaded='1';
              }catch(e){box.innerHTML='<div class="kb-muted">Ошибка подробного отчёта: '+esc(e.message)+'</div>';}
            }
             $('kbKills').onclick=()=>{mode='kills';$('kbKills').classList.add('active');$('kbDeaths').classList.remove('active');loadEvents();};
            $('kbDeaths').onclick=()=>{mode='deaths';$('kbDeaths').classList.add('active');$('kbKills').classList.remove('active');loadEvents();};
            $('kbReload').onclick=loadEvents;
            $('kbNotify').onchange=()=>{localStorage.setItem('albionKbNotify',$('kbNotify').checked?'1':'0');if(window.AlbionBridge)window.AlbionBridge.setMonitoring($('kbNotify').checked);};
            $('kbServer').onchange=()=>{if(player){player.server=$('kbServer').value;localStorage.setItem('albionKbPlayer',JSON.stringify(player));loadEvents();}};
            if(player){$('kbChosen').textContent='Персонаж: '+player.name+' · '+player.server;if(window.AlbionBridge)window.AlbionBridge.setPlayer(String(player.id),String(player.name),String(player.server));}
            if(window.AlbionBridge && $('kbNotify').checked)window.AlbionBridge.setMonitoring(true);
          })();


          window.__albionEnhancementsInstalled = true;
        })();
        (function(){
          const page=document.getElementById('albionRandomImagePage'); if(!page)return;
          page.innerHTML=\`<div style="max-width:900px;margin:12px auto;padding:16px;color:#eef3ff">
          <h2>Случайный поиск · 18+</h2><p style="color:#aab8cc">Каждый запуск выбирает один случайный сайт из списка из 60.</p>
          <label>Сгенерированный запрос</label><div id="adultQueryPreview" style="box-sizing:border-box;width:100%;padding:13px;margin:8px 0;background:#17243a;color:white;border:1px solid #52617a;border-radius:10px;line-height:1.55">Нажми «дрочить!»</div>
          <div style="display:flex;gap:8px;margin:10px 0"><button class="adultMode" data-mode="image" style="flex:1;background:#d9ad55;color:#172033">Фото</button><button class="adultMode" data-mode="gif" style="flex:1">GIF</button></div>
          <button id="adultSearchNow" style="width:100%;padding:15px;background:#d9ad55;color:#172033;font-weight:bold">Search</button>
          <div id="adultSearchStatus" style="margin:14px 0;color:#aab8cc">Подтверди возраст 18+.</div>
          <div style="min-height:260px;display:flex;align-items:center;justify-content:center;background:#080e18;border:1px solid #52617a;border-radius:16px;overflow:hidden">
          <img id="adultMediaImage" alt="Результат" referrerpolicy="no-referrer" style="display:none;max-width:100%;max-height:78vh;object-fit:contain">
          <video id="adultMediaVideo" controls autoplay muted loop playsinline style="display:none;width:100%;max-height:78vh"></video></div>
          <button id="adultNext" style="display:none;width:100%;margin-top:10px;padding:14px">обновить</button>
          <div id="adultAgeGate" style="position:fixed;inset:0;z-index:100000;background:#000e;display:flex;align-items:center;justify-content:center;padding:20px"><div style="max-width:400px;background:#17243a;border:1px solid #52617a;border-radius:18px;padding:22px"><h2>Только 18+</h2><p>Подтверди, что тебе исполнилось 18 лет. Материалы с несовершеннолетними исключены.</p><button id="adultConfirmAge" style="width:100%;padding:14px;background:#d9ad55;color:#172033">Мне есть 18 лет</button></div></div>
          </div>\`;
          const $=id=>page.querySelector('#'+id), status=$('adultSearchStatus'), img=$('adultMediaImage'), vid=$('adultMediaVideo'), next=$('adultNext'), preview=$('adultQueryPreview');
          const sites=[
            'pornhub.com','xvideos.com','xnxx.com','xhamster.com','redtube.com','youporn.com','tube8.com','spankbang.com','motherless.com','eporner.com','tnaflix.com','porn.com','porntrex.com','thumbzilla.com','hclips.com','sex.com','xgroovy.com','vporn.com','porndig.com','pornone.com','beeg.com','drtuber.com','nuvid.com','keezmovies.com','fapello.com','faphouse.com','fapnation.com','adultempire.com','bangbros.com','brazzers.com','realitykings.com','naughtyamerica.com','teamskeet.com','digitalplayground.com','wicked.com','evilangel.com','fakehub.com','julesjordan.com','mofos.com','nubiles.net','vixen.com','tushy.com','blacked.com','deeper.com','slayed.com','girlsway.com','lesbea.com','pornhd.com','pornmd.com','pornhd3x.com','fux.com','xvideos.red','pornrabbit.com','pornhits.com','sexvid.xxx','pornheed.com','nudevista.com','xvideos2.com','pornflip.com','porn300.com'
          ];
          const values={
            race:['Black','White','Latina','East Asian','South Asian','Southeast Asian','Middle Eastern','Mediterranean','Slavic','Nordic','Mixed ethnicity','African','Caribbean','Japanese','Korean','Chinese','Thai','Vietnamese','Filipina','Indian','Brazilian','Colombian','Mexican','Spanish','French','Italian','Greek','Turkish','Arab','Persian','Polynesian','Native American','Central Asian','Eastern European','Western European','African-American','Afro-Latina','Eurasian','Iberian','Balkan'],
            age:Array.from({length:43},(_,i)=>String(i+18)),
            pose:['missionary','cowgirl','reverse cowgirl','doggy style','standing','side-by-side','spooning','seated face-to-face','legs-up','lotus','edge of bed','prone','sideways','standing against wall','chair pose','kneeling','from behind','face-to-face standing','reclining','on top','side saddle','scissoring','oral intimacy','shower intimacy','couch intimacy','kitchen counter','lap sitting','bridge pose','wrapped legs','cross-legged','against a window','on a sofa','on a massage table','from the side','over the edge','seated embrace'],
            setting:['modern bedroom','luxury hotel suite','sunlit apartment','cozy living room','private poolside','beach house','penthouse','studio apartment','woodland cabin','urban loft','bathroom','shower room','spa suite','hotel balcony','country house','minimalist studio','warm attic room','modern kitchen','rooftop terrace','private villa','white photo studio','dark photo studio','candlelit room','rainy window setting','tropical resort','mountain lodge','yacht cabin','home office','dressing room','classic hotel room','garden patio','indoor pool','sauna','cinema lounge','industrial loft','art-deco suite'],
            body:['slim','athletic','curvy','petite','tall and slender','hourglass','soft curvy','fit muscular','average build','voluptuous','lean athletic','full-figured','pear-shaped','toned','strong build','delicate frame','broad-shouldered','long-legged','compact athletic','natural proportions','plus-size','willowy','柔和曲线','balanced proportions','dancer physique','gym-fit','thick thighs','narrow waist','soft hourglass','statuesque','medium build','toned legs','curvy athletic','slender petite','strong legs','graceful build'],
            hair:['long straight black hair','long wavy brown hair','short blonde bob','curly red hair','dark pixie cut','shoulder-length brunette hair','platinum blonde waves','auburn curls','long braided hair','high ponytail','messy bun','natural afro','sleek bob','chestnut waves','copper shoulder-length hair','dark layered hair','blonde ponytail','loose beach waves','short curly hair','long raven hair','silver bob','pink shoulder-length hair','blue-black hair','honey blonde curls','side-swept fringe','curtain bangs','wet-look hair','braided ponytail','voluminous curls','straight shoulder-length hair','shag haircut','french bob','long copper waves','dark red hair','soft brunette waves','textured crop'],
            breastShape:['natural round','teardrop','east-west','bell-shaped','asymmetric natural','wide-set natural','close-set','shallow upper pole','full lower pole','projected','sloped','athletic natural','soft natural','rounded natural','pendulous natural','compact natural','broad-based','narrow-based','evenly proportioned','subtle asymmetry','natural relaxed','full and rounded','gently sloped','wide-rooted','narrow-rooted','pear-shaped natural','balanced natural','soft teardrop','round-set','natural tapered','low-set natural','high-set natural','moderate projection','gentle contour','full lower curve','subtle profile'],
            breastSize:['very small','small','small-medium','medium','medium-large','large','very large','extra full','petite bust','modest bust','full bust','ample bust','natural small bust','natural medium bust','natural full bust','proportional bust','compact bust','rounded medium bust','slender frame with fuller bust','curvy full bust','balanced bust','moderate bust','voluminous bust','soft full bust','athletic small bust','natural generous bust','subtle bust','prominent bust','fuller natural bust','medium natural bust',' petite natural bust','large natural bust','rounded full bust','proportionate medium bust','wide-set full bust','soft medium bust']
          };
          const forms=[
            '{x}','adult performer, {x}','mature adult, {x}','natural look, {x}','professional photoshoot, {x}',
            'realistic style, {x}','amateur aesthetic, {x}','editorial style, {x}','cinematic look, {x}','high detail, {x}',
            'candid scene, {x}','glamour style, {x}','tasteful portrait, {x}','studio look, {x}','soft lighting, {x}',
            'natural lighting, {x}','close-up detail, {x}','full-body framing, {x}','classic aesthetic, {x}','modern aesthetic, {x}',
            'photorealistic, {x}','authentic appearance, {x}','elegant styling, {x}','casual styling, {x}','premium production, {x}',
            'natural candid look, {x}','cinematic composition, {x}','soft-focus aesthetic, {x}','high-resolution detail, {x}','professional adult photoshoot, {x}'
          ];
          function dictionary(list){
            const out=[];
            for(let a=0;a<list.length && out.length<1000;a++){
              for(let b=0;b<forms.length && out.length<1000;b++){
                out.push(forms[b].replace('{x}',list[a]));
              }
            }
            // Ensure exactly 1,000 distinct entries for each category.
            return [...new Set(out)].slice(0,1000);
          }
          const dictionaries={
            race:dictionary(values.race),age:dictionary(values.age),pose:dictionary(values.pose),
            setting:dictionary(values.setting),body:dictionary(values.body),hair:dictionary(values.hair),
            breastShape:dictionary(values.breastShape),breastSize:dictionary(values.breastSize)
          };
          let allowed=false,mode='image',request=0;
          $('adultConfirmAge').onclick=()=>{allowed=true;$('adultAgeGate').style.display='none';status.textContent='Возраст подтверждён. Нажми «дрочить!» для нового запроса.';};
          page.querySelectorAll('.adultMode').forEach(b=>b.onclick=()=>{mode=b.dataset.mode;page.querySelectorAll('.adultMode').forEach(x=>{x.style.background=x===b?'#d9ad55':'#27364d';x.style.color=x===b?'#172033':'#fff';});});
          const pick=key=>dictionaries[key][Math.floor(Math.random()*dictionaries[key].length)];
          function makePrompt(){
            const age=18+Math.floor(Math.random()*43);
            return [
              'adult '+pick('race'),
              age+' years old',
              pick('pose'),
              'in '+pick('setting'),
              pick('body')+' body type',
              pick('hair'),
              pick('breastShape')+' breast shape',
              pick('breastSize')+' breast size'
            ].join(', ');
          }
          function randomSite(){
            return sites[Math.floor(Math.random()*sites.length)];
          }
          function search(){
            if(!allowed){$('adultAgeGate').style.display='flex';return;}
            const q=makePrompt(), domain=randomSite(), id=++request;
            preview.textContent=q+' · сайт: '+domain;
            img.style.display='none';img.removeAttribute('src');vid.pause();vid.removeAttribute('src');vid.load();vid.style.display='none';next.style.display='none';
            status.textContent='Открываю результаты изображений на '+domain+'…';
            if(window.AlbionBridge&&window.AlbionBridge.searchGoogleImage)window.AlbionBridge.searchGoogleImage('ALBION_ADULT|'+domain+'|'+q,mode,id);
            else status.textContent='Поиск недоступен.';
          }
          $('adultSearchNow').onclick=search;next.onclick=search;
          window.__albionGoogleImageResult=(url,id)=>{
            if(id!==request)return;
            if(!url){status.textContent='Прямой файл не найден. Нажми «обновить» для нового запроса.';next.style.display='block';return;}
            if(mode==='gif'&&/\.(mp4|webm)([?#]|$)/i.test(url)){vid.src=url;vid.style.display='block';vid.load();vid.play().catch(()=>{});}
            else{img.onload=()=>status.textContent=(mode==='gif'?'GIF':'Фото')+' загружено';img.onerror=()=>{status.textContent='Источник заблокировал файл. Нажми «обновить».';next.style.display='block';};img.src=url;img.style.display='block';}
            next.style.display='block';
          };       })();
    """.trimIndent()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun createNativeNavigation(): LinearLayout {
        val buttons = linkedMapOf<String, Button>()
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(7), dp(6), dp(7), dp(6))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(22).toFloat()
                setColor(android.graphics.Color.rgb(25, 8, 29))
                setStroke(dp(1), android.graphics.Color.rgb(226, 66, 183))
            }
            elevation = dp(14).toFloat()
        }

        fun selectPage(page: String) {
            buttons.forEach { (key, button) ->
                val active = key == page
                button.backgroundTintList = android.content.res.ColorStateList.valueOf(
                    if (active) android.graphics.Color.rgb(226, 52, 177)
                    else android.graphics.Color.rgb(65, 17, 62)
                )
                button.setTextColor(
                    if (active) android.graphics.Color.rgb(255, 245, 252)
                    else android.graphics.Color.WHITE
                )
            }
        }

        fun addTab(label: String, page: String) {
            val button = Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 11f
                minHeight = dp(44)
                minimumHeight = dp(44)
                setPadding(dp(3), 0, dp(3), 0)
                backgroundTintList = android.content.res.ColorStateList.valueOf(
                    android.graphics.Color.rgb(45, 62, 88)
                )
                setTextColor(android.graphics.Color.WHITE)
                setOnClickListener {
                    hideAdultSearchResults()
                    selectPage(page)
                    if (::webView.isInitialized) {
                        val safePage = org.json.JSONObject.quote(if (page == "homeless") "image" else page)
                        webView.evaluateJavascript(if (page == "homeless") "window.__albionHomelessMode=true;window.__albionHomelessSearchMode=true;" else "window.__albionHomelessSearchMode=false;", null)
                        webView.evaluateJavascript("""
                            (function() {
                                const page = $safePage;
                                window.__albionPendingPage = page;
                                let attempts = 0;
                                function ensureImagePage() {
                                    let imagePage = document.getElementById('albionRandomImagePage');
                                    if (!imagePage) {
                                        imagePage = document.createElement('section');
                                        imagePage.id = 'albionRandomImagePage';
                                        document.body.appendChild(imagePage);
                                    }
                                    imagePage.style.cssText = 'display:none;box-sizing:border-box;max-width:900px;margin:18px auto;padding:18px;color:#fff0fa;background:radial-gradient(ellipse at top,#42152f 0%,#1b1024 48%,#0d0a16 100%);min-height:75vh;border:1px solid #a83276;border-radius:22px;box-shadow:0 0 28px rgba(236,72,153,.22)';
                                    if (!document.getElementById('albionAdultThemeStyle')) {
                                        const theme = document.createElement('style');
                                        theme.id = 'albionAdultThemeStyle';
                                        theme.textContent = `
                                          #albionRandomImagePage {font-family:system-ui,-apple-system,sans-serif!important;position:relative;overflow:hidden;background-image:radial-gradient(ellipse at 15% 8%,rgba(255,73,174,.22),transparent 34%),radial-gradient(ellipse at 88% 18%,rgba(145,72,255,.24),transparent 38%),linear-gradient(145deg,rgba(12,7,23,.88),rgba(43,12,40,.88)),url('https://images.unsplash.com/photo-1578632767115-351597cf2477?w=1200');background-size:cover;background-position:center;background-attachment:scroll}
                                          #albionRandomImagePage:before {content:'✦  ANIME 18+  ✦';display:block;text-align:center;padding:9px;margin:-18px -18px 16px;background:linear-gradient(90deg,rgba(80,18,67,.88),rgba(30,13,53,.92),rgba(80,18,67,.88));color:#ff9bd5;font-size:11px;letter-spacing:5px;text-shadow:0 0 12px #f0a}
                                          #albionRandomImagePage:after {content:'♡';position:absolute;right:14px;top:48px;font-size:56px;color:rgba(255,105,180,.12);pointer-events:none}
                                          #albionRandomImagePage h2 {color:#ff8acb!important;text-shadow:0 0 16px rgba(236,72,153,.45);letter-spacing:.3px}
                                          #albionRandomImagePage p,#albionRandomImagePage small {color:#d9b5cf!important}
                                          #albionRandomImagePage input,#albionRandomImagePage select {background:#160d1d!important;color:#fff0fa!important;border:1px solid #71345e!important;border-radius:11px!important;outline:none}
                                          #albionRandomImagePage input:focus,#albionRandomImagePage select:focus {border-color:#ff65b5!important;box-shadow:0 0 0 2px rgba(255,101,181,.18)}
                                          #albionRandomImagePage button {border:1px solid #a83c7e!important;border-radius:12px!important;background:linear-gradient(135deg,#7e245d,#451735)!important;color:#fff!important;box-shadow:0 4px 14px rgba(0,0,0,.24);font-weight:700;transition:filter .15s,transform .15s}
                                          #albionRandomImagePage button:active {transform:scale(.98);filter:brightness(1.2)}
                                          #albionRandomImagePage #adultSearchNow,#albionRandomImagePage #adultConfirm {background:linear-gradient(135deg,#ff65b5,#c02678)!important;border-color:#ff9bd1!important;color:#210d1b!important}
                                          #albionRandomImagePage #adultBuba {background:linear-gradient(135deg,#a855f7,#7027a8)!important;border-color:#d5a5ff!important}
                                          #albionRandomImagePage #adultFavoriteToggle {background:linear-gradient(135deg,#db2777,#9d174d)!important}
                                          #albionRandomImagePage #adultFavoritesOpen {background:linear-gradient(135deg,#54234d,#32162f)!important}
                                          #albionRandomImagePage #adultStatus {color:#ffacd8!important}
                                          #albionRandomImagePage #adultPrompt {background:#160d1d!important;border:1px solid #71345e!important;color:#fce7f3!important}
                                          #albionRandomImagePage #adultGate {background:rgba(8,3,12,.94)!important;backdrop-filter:blur(10px)}
                                          #albionRandomImagePage #adultGate > div {background:linear-gradient(145deg,#321329,#160d1d)!important;border:1px solid #d9469a!important;box-shadow:0 0 32px rgba(236,72,153,.28)}
                                        `;
                                        document.head.appendChild(theme);
                                    }
                                    if (imagePage.querySelector('#adultSearchNow')) return imagePage;
                                    imagePage.innerHTML = `
                                      <h2 style="margin:0 0 8px">Random search · 18+</h2>
                                      <p style="color:#aab8cc">Choose filters, then search. Results stay still until you select Previous or Next.</p>
                                      <div style="margin:12px 0;padding:12px;background:#17243a;border-radius:12px">
                                        <label style="display:block;margin-bottom:6px">RedGIFs tags (comma-separated; optional)</label>
                                        <input id="adultTags" type="text" placeholder="e.g. cosplay, dancing, outdoor" style="box-sizing:border-box;width:100%;padding:12px;border-radius:8px">
                                        <div style="display:grid;grid-template-columns:1fr 1fr;gap:10px;margin-top:10px">
                                          <label>Media type<select id="adultMediaType" style="display:block;width:100%;padding:10px"><option value="gif">GIF / video</option><option value="image">Photo</option></select></label>
                                          <label>Sort<select id="adultSort" style="display:block;width:100%;padding:10px"><option value="trending">Trending</option><option value="latest">Latest</option><option value="top7">Top this week</option></select></label>
                                        </div>
                                        <small style="display:block;color:#aab8cc;margin-top:8px">Only actual RedGIFs tags are applied. Leave tags empty to browse without a tag filter.</small>
                                      </div>
                                      <div style="margin:12px 0;padding:12px;background:#17243a;border-radius:12px">
                                        <label style="display:block;margin-bottom:6px">Find a creator / actress</label>
                                        <input id="adultCreatorName" type="text" placeholder="Enter creator or stage name" style="box-sizing:border-box;width:100%;padding:12px;border-radius:8px">
                                        <button id="adultFindCreator" style="width:100%;padding:12px;margin-top:8px">Search creator</button>
                                      </div>
                                      <button id="adultBuba" style="width:100%;padding:16px;margin:0 0 8px;background:#a855f7;color:white;font-weight:bold;font-size:18px">Random actress 🎲</button>
                                      <button id="adultRandomTag" style="width:100%;padding:16px;margin:0 0 8px;background:#3976a8;color:white;font-weight:bold;font-size:18px">Random tag 🎲</button>
                                      <div style="display:flex;gap:8px">
                                        <button id="adultSearchNow" style="flex:1;padding:16px;background:#d9ad55;color:#172033;font-weight:bold;font-size:18px">Поиск</button>
                                        <button id="adultLatestGif" style="flex:1;padding:16px;background:#3976a8;color:white;font-weight:bold;font-size:16px">Последняя GIF</button>
                                      </div>
                                      <div style="display:flex;gap:8px;margin-top:8px">
                                        <button id="adultFavoriteToggle" style="flex:1;padding:13px;background:#8b5cf6;color:white;font-weight:bold">♡ В избранное</button>
                                        <button id="adultFavoritesOpen" style="flex:1;padding:13px;background:#334b68;color:white;font-weight:bold">Избранное (0)</button>
                                      </div>
                                      <div id="adultStatus" style="margin:12px 0;color:#aab8cc">Confirm that you are 18 or older.</div>
                                      <div id="adultPrompt" style="padding:12px;background:#17243a;border-radius:10px;overflow-wrap:anywhere">Your search query will appear here.</div>
                                      <div style="display:flex;gap:10px;margin-top:10px">
                                        <button id="adultPrevious" style="flex:1;padding:14px">← Предыдущая</button>
                                        <button id="adultNext" style="flex:1;padding:14px">Следующая →</button>
                                      </div>
                                      <div style="min-height:220px;margin-top:10px;display:flex;align-items:center;justify-content:center;background:#080e18;border-radius:14px;overflow:hidden">
                                        <img id="adultFallbackResult" style="display:none;max-width:100%;max-height:70vh;object-fit:contain">
                                        <video id="adultVideoResult" controls playsinline loop style="display:none;max-width:100%;max-height:70vh"></video>
                                      </div>
                                      <div id="adultGate" style="position:fixed;inset:0;z-index:100000;background:#000e;display:flex;align-items:center;justify-content:center;padding:20px"><div style="max-width:400px;background:#17243a;border:1px solid #52617a;border-radius:18px;padding:22px"><h2>Только 18+</h2><p>Подтверди, что тебе исполнилось 18 лет.</p><button id="adultConfirm" style="width:100%;padding:14px;background:#d9ad55;color:#172033">Мне есть 18 лет</button></div></div>
                                    `;
                                    const sites = ['pornhub.com','xvideos.com','xnxx.com','xhamster.com','redtube.com','youporn.com','tube8.com','spankbang.com','motherless.com','eporner.com','tnaflix.com','porn.com','porntrex.com','thumbzilla.com','hclips.com','sex.com','xgroovy.com','vporn.com','porndig.com','pornone.com','beeg.com','drtuber.com','nuvid.com','keezmovies.com','fapello.com','faphouse.com','fapnation.com','adultempire.com','bangbros.com','brazzers.com','realitykings.com','naughtyamerica.com','teamskeet.com','digitalplayground.com','wicked.com','evilangel.com','fakehub.com','julesjordan.com','mofos.com','nubiles.net','vixen.com','tushy.com','blacked.com','deeper.com','slayed.com','girlsway.com','lesbea.com','pornhd.com','pornmd.com','pornhd3x.com','fux.com','xvideos.red','pornrabbit.com','pornhits.com','sexvid.xxx','pornheed.com','nudevista.com','xvideos2.com','pornflip.com','porn300.com'];
                                    // Snapshot of 1,000 performer names; the button always picks one at random.
                                    const performers = ["Lana Rhoades","Mia Khalifa","Riley Reid","Abella Danger","Maitland Ward","Mia Malkova","Adriana Chechik","Jessica Jaymes","Brandi Love","Nicole Aniston","Leolulu","Lela Star","Angela White","Alexis Texas","Lena Paul","Ava Addams","Lisa Ann","Kimmy Granger","Dillion Harper","Kendra Lust","Dani Daniels","Elsa Jean","Xev Bellringer","Sara Jay","Alexis Fawx","Asa Akira","Lena The Plug","Sarah Banks","Madison Ivy","Jessa Rhodes","Kim Kardashian","Piper Perri","Cherie DeVille","Bridgette B","Danika Mori","Eva Lovia","Tori Black","Emily Willis","Karma Rx","Janice Griffith","Valentina Nappi","Peta Jensen","August Ames","Sasha Grey","Leah Gotti","Nicolette Shea","Cory Chase","Victoria Cakes","Autumn Falls","Rae Lil Black","Mandy Muse","Mandy Flores","Gabbie Carter","Karlee Grey","Lexi Lore","Kelsi Monroe","Teanna Trump","Little Caprice","Kendra Sunderland","Dee Williams","Lady Fyre","Megan Rain","Gina Valentina","Kenzie Reeves","Rose Monroe","Sophie Dee","Veronica Rodriguez","Valentina Jewels","Julie Cash","Sunny Leone","Lucy Cat","Alina Lopez","Diamond Jackson","Christy Mack","Luna Star","Krissy Lynn","Moriah Mills","Rachel Starr","Allison Parker","Miss Banana","Lexi Luna","Savannah Sixx","Ashley Alban","Indigo White","Gianna Michaels","Athena Faris","Natasha Nice","Molly Jane","Julia Ann","Blair Williams","Harley Dean","Romi Rain","Amanda Cerny","Lindsey Love","Victoria June","Aaliyah Hadid","Hitomi Tanaka","Phoenix Marie","Pamela Rios","Brianna Beach","Bryci","MyKinkyDope","Jayden James","Alura TNT Jenson","Alison Tyler","Eva Notty","Anissa Kate","Remy Lacroix","Aletta Ocean","Ariella Ferrera","Britney Amber","Evi Rei","Mia Melano Official","MySweetApple","Kira Noir","Sammie Rhodes","Gia Paige","Anna Bell Peaks","Esperanza Gomez","Marsha May","Audrey Bitoni","Jennifer Lawrence","Eliza Ibarra","Kirara Asuka","Vina Sky","Honey Gold","Kenzie Madison","Jade Jordan","Melody Marks","Jodi West","Ryan Conner","Elles","Stella Cox","Jada Stevens","Valerie Kay","Canela Skin","Ai Uehara","Sasha Foxxx","Kagney Linn Karter","Cherry Crush","Layla London","Katie Cummings","Abella Anderson","Lauren Phillips","Nikki Benz","Jasmine Jae","Charity Crawford","Bonnie Rotten","Anri Okita","Maya Bijou","Yua Mikami","Nina Hartley","Naomi Woods","Purple Bitch","Katrina Jade","Ariana Marie","Kylie Page","Aidra Fox","AJ Applegate","Alina Belle","Veronica Avluv","Siri","Faye Reagan","Adria Rae","Anastasia Knight","Kissa Sins","Gianna Dior","Lexi Belle","Chanel Preston","Bailey Brooke","Jynx Maze","Holly Michaels","Liya Silver","Pinky","Farrah Abraham","Richelle Ryan","Sydney Cole","India Summer","Brandi Bae","Violet Myers","Brooklyn Chase","Ella Knox","Jasmine Grey","Katana Kombat","Stacy Cruz","Emma Hix","LUNAxJAMES","Tiffany Haze","Abigail Mac","Jia Lissa","Mila Azul","Cassidy Banks","Gina Gerson","Amia Miley","Alex Blake","Vanessa Cage","Madeincanarias","Jenna Jameson","Yui Hatano","Apolonia Lapiedra","Clara Morgane","Maddy Rose","Aubrey Black","Ella Hughes","Dakota Skye","Kawaii Girl","Ivy Lebelle","Olivia Austin","Julia","Melanie Hicks","Larkin Love","Priya Rai","Kiara Mia","Daisy Stone","Stormy Daniels","Keisha Grey","Nikko Jordan","Brittney White","Kayden Kross","August Taylor","Saya Karim","Alexa Grace","Chastity","Yhivi","Zoey Holloway","Susi Gala","Meana Wolf","Natalia Starr","Clover Baltimore","Julianna Vega","Kiss","Lexy Roxx","Reagan Foxx","Naomi Russell","Elena Koshka","Katie Kush","Amy Anderssen","Kendra Spade","Abigaile Johnson","Krystal Boyd","Sharon Lee","Demi Sutra","Cecilia Lion","Ava Devine","Skyla Novea","Sophia Leone","Anya Olsen","Alexis Crystal","Nina Elle","Jade Kush","Caroline Pierce","Celestia Vega","Maria Ozawa","Haley Reed","Pamela Anderson","Alix Lynx","Lucie Wilde","Franceska Jaimes","Anya Ivy","Brittanya Razavi","Maru Karv","Arabelle Raphael","Lara Croft","Samantha Saint","Ms London","Cherokee D Ass","Emylia Argan","Alex Grey","Serena Stevens","Belen Rodriguez","Anna Polina","Nia Nacci","Stoya","Desiree Dulce","Holly Hendrix","Sofia Rose","Princess Leia","Hime Marie","Dolly Little","Paris Hilton","Miss Raquel","Lacy Lennon","Alina Li","Mistress T","Aubrey Sinclair","Aria Lee","Carolina Sweets","Katrina Moreno","Anne Hathaway","Mia","Kylie Quinn","Connie Carter","Ashley Sinclair","Sora Aoi","Shyla Stylez","Tila Tequila","Kristen Scott","Sarah Vandella","Ginebra Bellucci","Ashlynn Brooke","Karla Kush","Aria Alexander","Jenni Lee","Sensual Jane","Bree Olson","Kayla Kayden","Uma Jolie","Ava Taylor","Heather Brooke","Kyler Quinn","Jenna Haze","Tera Patrick","Lily Rader","Darcie Dolce","Kiki Minaj","Monique Alexander","Whitney Wright","Hannah Hays","Hazel Moore","Riley Steele","Kendall Woods","Emanuelly Raquel","Adriana Maya","Lucy Li","Lily Adams","Carter Cruise","Yuma Asami","Skin Diamond","Mia Bandini","Katie Morgan","Ashley Adams","Rebecca Moore","Lily Love","April O'Neil","Katsuni","Vanessa Veracruz","Angelina Castro","Emily Bloom","Cassidy Klein","Cadey Mercury","Miss Alice","Katie Banks","Cali Carter","Jada Fire","Leonie Pur","Bella Brookz","Nessa Devil","Penny Pax","Naomi Swann","Gia Derza","Violet Starr","JUNE LIU","Anastasia Lux","Mia Linz","Aimi Yoshikawa","Akiho Yoshizawa","Aria Sky","Rebeca Linares","Kate Upton","Jennifer White","Rachel Steele","Monica Santhiago","Nikita Bellucci","Cameron Canela","Lady Sonia","Maserati","Jill Kassidy","Bella Bellz","Malena Morgan","Melissa Moore","Cytheria","Roberta Gemma","Veronica Leal","Liza Del Sierra","Kelly Divine","Jesse Jane","Janet Mason","Alanah Rae","Belle Knox","Nina Kayy","Jasmine James","Summer Hart","Alena Croft","Carmella Bing","Nina North","Georgie Lyall","Stella Raee","Mia Queen","Nadia Ali","Marry Queen","Noelle Easton","Lelu Love","Foxy Di","Eva Angelina","Amirah Adara","Korina Kova","Nyomi Banxxx","Crystal Rush","Frida Sante","Ashly Anderson","Hannah Brooks","Syren De Mer","Jasmine Mendez","Brooke Beretta","Nikki Brooks","Evelin Stone","Bunny Colby","Belladonna","Alessa Savage","Kianna Dior","Emma Stone","Diamond Kitty","Nekane","Lola Fae","Helena Price","Jenny Blighe","Pristine Edge","Dylan Ryder","Alexa Tomas","Bridget Powers","Angel Wicky","Katee Owen","Priscilla Salerno","Jillian Janson","Tessa Fowler","Azumi Mizushima","MissaX","Julie Kay","Sofi Ryan","Nancy A","Shae Summers","Alexis Andrews","Rachel Roxxx","Ashley Fires","Aryana Adin","Silvia Saige","Paige Turnah","Jessie Rogers","Tara Tainton","Ashley Barbie","Tory Lane","Dirty Tina","Alyssa Hart","Dani Jensen","Mallory Sierra","Blaire Ivory","Charlee Chase","Kiara Cole","Kelly Madison","Mercedes Carrera","Rebecca More","Natalie Lust","Amaranta Hank","Toy","Angelina Valentine","Raylene","Sybil Stallone","Jessica Robbin","Hidori Rose","Britney Light","Deauxma","Amarna Miller","Jaye Summers","Kleio Valentien","Lexi Aaane","Brenna Sparks","Izzy Bell","Liza Rowe","Mia Marin","Jayden Starr","Ella Silver","Amber Hahn","Jamie Young","Kennedy Leigh","Amilia Onyx","Momoka Nishina","Mary Moody","Kaley Cuoco","Jane Wilde","Jolee Love","Ariana Aimes","Tiffany Watson","Chanell Heart","Reya Sunshine","Skyler Luv","Chloe Amour","Miho Ichiki","Ryan Keely","Ameri Ichinose","Jessica Nigri","Kortney Kane","Kimber Lee","Blondie Fesser","Harmony Reigns","Briana Banks","Erika Momotani","Vanessa Blue","Shoko Takahashi","Emma Butt","Reena Sky","Naughty Allie","Tsubasa Amami","Lucy Doll","Silvia Saint","Emma Starr","Blake Mitchell","Lily Thai","Vanna Bardot","Sienna West","Proxy Paige","Arya Fae","Aische Pervers","Lulu Chu","Elisa Sanches","Misty Stone","Heather Vahn","Holly Halston","Marina Visconti","Kali Roses","Evelyn Claire","Vienna Black","Alex Coal","Bella Rose","Leigh Darby","Sheridan Love","Alex Tanner","Airi Suzumura","Whitney Westgate","Brittany Elizabeth","Harmony Wonder","Ivy Wolfe","Wanda Nara","Megan Sage","Karissa Kane","Marley Brinx","Rola Takizawa","Nathaly Cherie","Sabrina Sabrok","Anny Aurora","Africa Sexxx","Jenaveve Jolie","Rei Mizuna","Allie Haze","Asahi Mizuno","Honey Moon","Codi Vore","Mia Li","Ginger Banks","Charlotte Sartre","Viola Bailey","Kaho Shibuya","Katya Rodriguez","Melanie Rios","Bree Daniels","Sara Tommasi","Mea Melone","Red Fox","Jayla Foxx","Blanche Bradburry","Spicy J","Kaylani Lei","Cathy Heaven","Cherry Kiss","Persia Monir","Ana Foxxx","Danni Rivers","Kalina Ryu","Katerina Hartlova","Diamond Foxxx","Luna Skye","Kenna James","Sunny Lane","Cream","Gina Devine","Goddess","Amy Reid","Britt James","Young Devotion","Fiona Fuchs","Chloe Lamour","Ivy Aura","Savannah Bond","Leilani Leeane","Karen Fisher","Daisy Marie","Julia Boin","Ava Dalush","Molly Stewart","Traci Lords","Tiffany Thompson","Sofia Gucci","Mary Jane","Coco Vandi","Christie Stevens","Gigi Rivera","Natalie Monroe","Alli Rae","Alessandra Jane","Alexis Rodriguez","Emily Grey","Ryan Ryans","Lara Cumkitten","Gina Wild","Kristen Stewart","Skylar Valentine","Daphne Rosen","Jasmine Webb","Black Angelika","Vanessa Videl","Rikki Six","Addie Andrews","Joseline Kelly","Madelyn Marie","Mana Sakura","London Keyes","Snow White","Luna Love","Amber Chase","Angel","Katya Clover","Morgan Lee","Bibi Jones","Lily Labeau","Tiffany Tatum","Kurea Hasumi","Sugar Baby","Jewels Jade","Gianna Nicole","Sofie Reyez","Jessica Bangkok","Sabrina Nichole","Priya Price","Sofia Nix","Katrin Tequila","Helena Danae","Darla Crane","Lady Dee","Virgo Peridot","Mujer Luna Bella","Chloe Night","Brooke Wylde","Mei Matsumoto","Eva Henger","Krystal Swift","Madison Scott","Rebecca Volpetti","Fernandinha Fernandez","Megan Salinas","Tana Lea","Madisin Lee","Samantha 38g","Kate Truu","Jazmin Grey","Alice March","Harley Jade","Rahyndee James","Raven Hart","Dava Foxx","Saori Hara","Luna Rival","Cindy Starfall","Osa Lovely","Ryan Smiles","Mao Hamasaki","Jess Ryan","China Matsuoka","Nina Rotti","Kitty","Mackenzie Moss","Ariel","Alexa Vega","Victoria Banxxx","Tanya Tate","Summer Ray","Kitty Caprice","Joanna Angel","Lady Gaga","Yumi Kazama","Lyra Law","Sofia Vergara","Alycia Starr","Margo Sullivan","Isis Love","Clea Gaultier","Harriet Sugarcookie","Mia Magma","Daisy Lee","Emily Addison","Teen Kasia","Jewelz Blu","Ayumi Anime","Molly Mae","Bruna Ferraz","Arietta Adams","Luna Corazon","Kay Parker","Roxy Reynolds","HotKinkyJo","Lacey Duvalle","Skye Blue","Ava Koxxx","Angel Emily","Kenzie Taylor","Nicole Bexley","Cadence Lux","Mason Moore","Brandy Talore","Sibel Kekilli","Schnuggie91","Sinn Sage","Shay Fox","Bambi Black","Chloe Cherry","Kate England","Sheena Shaw","Joslyn Jane","Robin Mae","Eve Lawrence","Lyla Lei","Angel Lima","Selen","Haley Ryder","Ash Hollywood","Alexis Adams","Carmen Electra","Nikki Delano","Janeth Rubio","India","Bobbi Starr","Josy Black","Lily Ivy","Alyssia Kent","Marica Hase","Karmen Karma","Khloe Kapri","Milly Dabbraccio","Milena Velba","Reiko Kobayakawa","Green Eyes","Sheena Ryder","Diamond Monroe","Emiri Suzuhara","Lilly Ford","Sheila Ortega","Demi Lopez","Alex Black","Samantha Rone","Aika Yumeno","Karissa Shannon","Destiny Dixon","Riley Nixon","Chloe","Puma Swede","Tina Kay","Casey Calvert","Amai Liu","Chloe Lamb","Carolina Abril","Chloe Foster","Lilith Lust","Angel Smalls","Melody Petite","Aaliyah Love","Dana DeArmond","Abbie Maley","Nicole Kidman","Misha Cross","Kathia Nobili","Kenya","Anikka Albrite","Emme White","Taylor White","Ellie Idol","Julie Skyhigh","Andi James","Christiana Cinn","Emma Mae","Dana Vespoli","Paige Owens","Lily Carter","Aino Kishi","Veronica Vain","Cara Cum","Candice Dare","Venus Afrodita","Penelope Cruz","Kaden Kole","Tara Holiday","Lola Myluv","Kim Holland","Tina Yuzuki","Jennifer Love Hewitt","Shione Cooper","Littlesubgirl","Liv Wild","Amber Alena","Isabelle Deltore","Amber Jade","Kate Bloom","Emily Lynne","Momo Sakura","Wifey","Annette Schwarz","Vivian Schmitt","Marina Beaulieu","Nina Mercedez","Peaches","Carmen Valentina","Allie Nicole","Hope Harper","Athena Rayne","Zoe Bloom","Rebel Lynn","Iwia","Sara Jean Underwood","Dillion Carter","Sheri Vi","Madison Chandler","Sarah Jessie","Rosalyn Sphinx","Darcia Lee","Victoria Justice","Nicky Ferrari","Rocky Emerson","Taylor Sands","Miss Brat","Kristina Rose","Vanessa Decker","Gabriella Paltrova","Anie Darling","Jaclyn Taylor","Daisy Dabs","Lilli Vanilli","Ariel Rebel","Avi Love","Kate Winslet","Jelena Jensen","Emiri Okazaki","Ginger Lynn","Olivia O Lovely","Eve Sanders","Ai Sayama","Erica Fontes","Keri Love","Lili Love","Mimi Faust","Hana Haruna","Alexis Monroe","Mindi Mink","Ana Rose","Natalie Knight","Gabriela Lopez","Gogo Fukme","Shawna Lenee","Sarah Young","Riley Star","Kapri Styles","Mackenzie Mace","Christy Canyon","Ember Snow","Lisa Sparxxx","Monica Roccaforte","Yuu Shinoda","Tasha Reign","Bettie Bondage","Codi Bryant","Chyna","Charley Chase","Juelz Ventura","Jenna Presley","Harlow Harrison","Carmen Caliente","Laura Teen","Rio Hamasaki","Claudia Marie","CJ Miles","Lovely Lilith","Carmen Hayes","Sophie Anderson","Jazmine Cashmere","Mandy Kay","Savannah Fox","Rita Peach","Kesha Ortega","The Body XXX","Tanner Mayes","Tiffany Mynx","Mal Malloy","Hanna Hilton","Assh Lee","Gauge","Latex Lucy","Shion Utsunomiya","Amber Blank","Julia Paes","Staci Silverstone","Michele James","Havana Ginger","Jessica Drake","Marcia Imperator","Roxy Raye","Chanel Shortcake","Leigh Raven","Breanne Benson","Molly Bennett","Danica Collins","Ayumi Shinoda","Brett Rossi","Cody Lane","Erica Lauren","Belle Claire","Ann Marie Rios","Cece Capella","Kelly Star","Nikki Hearts","Angell Summers","Black Cat","Amy Brooke","Katrina Kaif","Ruri Saijo","Jasmine Caro","Kiki Daire","Monica Mattos","Dani Dolce","Pamela Sanchez","Veruca James","Samantha Mack","Danika","Lola Foxx","Evelyn Lin","Angel Dark","Sharon Stone","Fabiane Thompson","Jasmine Vega","Anita Blonde","Gemma Massey","Hailey Little","Momo","Inna Innaki","Devon","Alina West","Daisy Summers","Jodi Taylor","Claire Castel","Mandy Dee","Danielle Derek","Stacie Starr","Yuna Shiina","Chloe Temple","Cicciolina","Nikki Sims","Ivy Rose","Elena Grimaldi","Ashley Lane","Francesca Le","Lexi Dona","Beauty Dior","Sara Stone","Tia Cyrus","Abby Lee Brazil","Abbey Rain","Michelle Thorne","Anastasia Rose","Chessie Kay","Presley Hart","Caro Cream","Sandra Romain","Dolly Leigh","Luna Lovely","Nyx Baltimore","Arianna Knight","Paulina Soul","Katie Price","Kitten","Lucia Nieto","Hot Wife Rio","Nickey Huntsman","Eufrat","Melissa Debling","Kelly Hart","Athena Palomino","Selena Green Vargas","Becky Bandini","Delta White","Shiori Tsukada","Nata Lee","Pocahontas","Mona Wales","Jenny McCarthy","Jessie Volt","Karlie Montana","Tsubomi","Jeny Smith","Rharri Rhound","Vicki Chase","Zoey Monroe","Kakey","Luscious Lopez","Dee Siren","Alexis Brill"];
                                    const sexPoses = ['missionary position','cowgirl position','reverse cowgirl position','doggy style','spooning position','standing sex','side-by-side position','69 position','oral sex scene','anal sex scene','lesbian scene','threesome scene','solo masturbation scene','couple intimate scene'];
                                    const videoFormats = ['POV scene','amateur scene','professional studio scene','romantic couple scene','hardcore scene','softcore scene','long scene','short clip','compilation video','interracial scene','MILF scene','girl-girl scene','roleplay scene','outdoor scene','shower scene'];
                                    const choose = a => a[Math.floor(Math.random()*a.length)];
                                    let bubaMode = false, randomTagMode = false, latestGifMode = false;
                                    let allowed = false, mode = 'image';
                                    const $ = id => imagePage.querySelector('#'+id);
                                    $('adultConfirm').onclick = () => { allowed=true; $('adultGate').style.display='none'; $('adultStatus').textContent='Загружаю самое новое видео с RedGIFs…'; latestGifMode=true; bubaMode=false; randomTagMode=false; setTimeout(()=>$('adultSearchNow').click(),180); };
                                    $('adultFindCreator').onclick = () => {
                                      const name=$('adultCreatorName').value.trim();
                                      if(!name){$('adultStatus').textContent='Enter a creator or stage name first.';return;}
                                      window.__albionRequestedMode='creator';
                                      $('adultSearchNow').click();
                                    };
                                    const suggestionBoxes = {};
                                    let autocompleteRequest = {tag:0, creator:0};
                                    function setupAutocomplete(inputId, kind) {
                                      const input = $(inputId);
                                      const box = document.createElement('div');
                                      box.style.cssText='display:none;position:relative;z-index:50;background:#101b2b;border:1px solid #526783;border-radius:8px;margin-top:4px;max-height:220px;overflow-y:auto';
                                      input.parentNode.appendChild(box);
                                      suggestionBoxes[kind]=box;
                                      let timer=null;
                                      input.addEventListener('input', () => {
                                        clearTimeout(timer);
                                        const value=input.value.trim();
                                        if(value.length<2){box.style.display='none';return;}
                                        timer=setTimeout(() => {
                                          const id=++autocompleteRequest[kind];
                                          if(window.AlbionBridge && window.AlbionBridge.autocompleteRedgifs) window.AlbionBridge.autocompleteRedgifs(kind,value,id);
                                        },320);
                                      });
                                      input.addEventListener('keydown', e => {
                                        if(e.key==='Escape') box.style.display='none';
                                        if(e.key==='Enter' && box.firstElementChild){e.preventDefault();box.firstElementChild.click();}
                                      });
                                      document.addEventListener('click', e => {if(!box.contains(e.target)&&e.target!==input)box.style.display='none';});
                                    }
                                    window.__albionAutocompleteResult = (kind, json, requestId) => {
                                      if(requestId!==autocompleteRequest[kind]) return;
                                      const box=suggestionBoxes[kind]; if(!box)return;
                                      let items=[]; try{items=JSON.parse(json);}catch(e){}
                                      box.innerHTML='';
                                      items.forEach(item=>{
                                        const row=document.createElement('button');
                                        row.type='button'; row.style.cssText='display:flex;justify-content:space-between;gap:10px;width:100%;padding:10px;background:transparent;color:#fff;border:0;border-bottom:1px solid #29394f;text-align:left';
                                        const label=document.createElement('span');label.textContent=item.label;
                                        const count=document.createElement('small');count.style.color='#9fb1c9';count.textContent=item.count>0?Number(item.count).toLocaleString():'';
                                        row.append(label,count);
                                        row.onclick=()=>{
                                          const input=$(kind==='tag'?'adultTags':'adultCreatorName');
                                          if(kind==='tag'){
                                            const values=input.value.split(',').map(x=>x.trim()).filter(Boolean);
                                            const current=values.pop()||'';
                                            values.push(item.value);
                                            input.value=values.join(', ')+', ';
                                          }else input.value=item.value;
                                          box.style.display='none'; input.focus();
                                        };
                                        box.appendChild(row);
                                      });
                                      box.style.display=items.length?'block':'none';
                                    };
                                    setupAutocomplete('adultTags','tag');
                                    setupAutocomplete('adultCreatorName','creator');
                                    $('adultBuba').onclick = () => { bubaMode=true; randomTagMode=false; $('adultSearchNow').click(); };
                                    $('adultRandomTag').onclick = () => { randomTagMode=true; bubaMode=false; $('adultSearchNow').click(); };
                                    $('adultLatestGif').onclick = () => { latestGifMode=true; bubaMode=false; randomTagMode=false; $('adultSearchNow').click(); };
                                    $('adultSearchNow').onclick = () => {
                                      if (!allowed) { $('adultGate').style.display='flex'; return; }
                                      let prompt;
                                      let searchPayload;
                                      if (latestGifMode) {
                                        prompt = 'Latest GIF uploaded to RedGIFs';
                                        searchPayload = 'LATEST_GIF';
                                      } else if (randomTagMode) {
                                        prompt = 'Random RedGIFs tag';
                                        searchPayload = 'RANDOM_TAG';
                                      } else if (bubaMode) {
                                        prompt = 'Random creator';
                                        searchPayload = 'RANDOM_ACTRESS';
                                      } else if (window.__albionRequestedMode === 'creator') {
                                        const name=$('adultCreatorName').value.trim();
                                        prompt = 'Creator search: '+name;
                                        searchPayload = 'ACTRESS_SEARCH|'+name+'|'+$('adultMediaType').value;
                                        window.__albionRequestedMode='';
                                      } else {
                                        const tags=$('adultTags').value.trim();
                                        const mediaType=$('adultMediaType').value;
                                        const sort=$('adultSort').value;
                                        prompt = 'Tags: '+(tags||'none')+' · '+mediaType+' · '+sort;
                                        searchPayload = ['TAGS',mediaType,sort,tags].join('|');
                                        mode=mediaType;
                                      }
                                      bubaMode = false; randomTagMode = false; latestGifMode = false;
                                      const domain=(window.__albionHomelessSearchMode?'adultembed.com':'redgifs.com');
                                      $('adultPrompt').textContent=prompt+' · site: '+domain;
                                      $('adultStatus').textContent='Открываю поиск на '+domain+'…';
                                      const query=searchPayload;
                                      const requestId=(window.__adultReq=(window.__adultReq||0)+1);
                                      const result=$('adultFallbackResult');
                                      const video=$('adultVideoResult');
                                      let mediaCandidates=[], mediaIndex=-1;
                                      result.onload=null;result.onerror=null;result.removeAttribute('src');result.style.display='none';
                                      video.pause();video.removeAttribute('src');video.load();video.style.display='none';
                                      $('adultPrevious').disabled=true;$('adultNext').disabled=true;
                                      const showCandidate=(index)=>{
                                        if(index<0||index>=mediaCandidates.length)return;
                                        mediaIndex=index;
                                        const url=mediaCandidates[index];
                                        result.onload=null;result.onerror=null;video.onerror=null;video.onloadeddata=null;
                                        result.style.display='none';video.style.display='none';
                                        result.removeAttribute('src');video.pause();video.removeAttribute('src');video.load();
                                        const isVideo=/\.(?:mp4|webm)(?:[?#]|$)/i.test(url);
                                        if(isVideo){
                                          video.onloadeddata=()=>{$('adultStatus').textContent='GIF/video '+(mediaIndex+1)+' of '+mediaCandidates.length+' loaded. Playback will not auto-advance.';video.play().catch(()=>{});};
                                          video.onerror=()=>{$('adultStatus').textContent='This media file could not be played. Use Next GIF or Previous GIF.';};
                                          video.src=url;video.style.display='block';video.load();
                                        }else{
                                          result.onload=()=>{$('adultStatus').textContent='Image '+(mediaIndex+1)+' of '+mediaCandidates.length+' loaded.';};
                                          result.onerror=()=>{$('adultStatus').textContent='This media file could not be loaded. Use Next GIF or Previous GIF.';};
                                          result.src=url;result.style.display='block';
                                        }
                                        $('adultPrevious').disabled=mediaIndex<=0;
                                        $('adultNext').disabled=mediaIndex>=mediaCandidates.length-1;
                                        if(typeof refreshFavoriteButton==='function')refreshFavoriteButton();
                                      };
                                      // Native SharedPreferences are the durable source of truth.
                                      // Migrate any older WebView localStorage favorites on first launch.
                                      const readFavorites=()=>{
                                        try{
                                          if(window.AlbionBridge&&window.AlbionBridge.loadAdultFavorites){
                                            const nativeRaw=window.AlbionBridge.loadAdultFavorites();
                                            const nativeList=JSON.parse(nativeRaw||'[]');
                                            if(Array.isArray(nativeList)&&nativeList.length)return nativeList.filter(x=>x&&typeof x.url==='string');
                                            const legacy=JSON.parse(localStorage.getItem('albionFavoriteMedia')||'[]');
                                            const clean=Array.isArray(legacy)?legacy.filter(x=>x&&typeof x.url==='string'):[];
                                            if(clean.length)window.AlbionBridge.saveAdultFavorites(JSON.stringify(clean));
                                            return clean;
                                          }
                                          return JSON.parse(localStorage.getItem('albionFavoriteMedia')||'[]').filter(x=>x&&typeof x.url==='string');
                                        }catch(e){return[];}
                                      };
                                      const writeFavorites=list=>{
                                        const clean=Array.isArray(list)?list.filter(x=>x&&typeof x.url==='string'):[];
                                        const json=JSON.stringify(clean);
                                        try{localStorage.setItem('albionFavoriteMedia',json);}catch(e){}
                                        let result='ERROR: Android storage bridge unavailable';
                                        try{
                                          if(window.AlbionBridge&&window.AlbionBridge.saveAdultFavorites)
                                            result=String(window.AlbionBridge.saveAdultFavorites(json)||'ERROR: empty response');
                                        }catch(e){result='ERROR: '+(e.message||String(e));}
                                        $('adultFavoritesOpen').textContent='Избранное ('+clean.length+')';
                                        if(result.startsWith('OK:'))
                                          $('adultStatus').textContent='СОХРАНЕНО НА УСТРОЙСТВО: '+clean.length+' · '+result;
                                        else
                                          $('adultStatus').textContent='ОШИБКА СОХРАНЕНИЯ: '+result;
                                        return result;
                                      };
                                      const refreshFavoriteButton=()=>{const list=readFavorites();$('adultFavoritesOpen').textContent='Избранное ('+list.length+')';const current=mediaCandidates[mediaIndex];$('adultFavoriteToggle').textContent=list.some(x=>x.url===current)?'♥ Убрать из избранного':'♡ В избранное';};
                                      writeFavorites(readFavorites());
                                      $('adultFavoriteToggle').onclick=()=>{
                                        const url=mediaCandidates[mediaIndex];if(!url){$('adultStatus').textContent='Сначала открой ролик.';return;}
                                        const list=readFavorites();const at=list.findIndex(x=>x.url===url);
                                        if(at>=0){list.splice(at,1);$('adultStatus').textContent='Удалено из избранного.';}
                                        else{list.unshift({url:url,addedAt:Date.now()});$('adultStatus').textContent='Добавлено в избранное.';}
                                        writeFavorites(list);refreshFavoriteButton();
                                      };
                                      $('adultFavoritesOpen').onclick=()=>{
                                        const list=readFavorites();
                                        if(!list.length){$('adultStatus').textContent='Избранное пока пустое. Открой ролик и нажми «В избранное».';return;}
                                        mediaCandidates=list.map(x=>x.url);$('adultPrompt').textContent='Избранное · '+list.length+' сохранённых роликов';
                                        $('adultStatus').textContent='Твои сохранённые ролики. Листай кнопками выше.';
                                        showCandidate(0);
                                      };
  
                                      const navigateCandidate=(step)=>{
                                        const target=mediaIndex+step;
                                        if(target>=0&&target<mediaCandidates.length)showCandidate(target);
                                      };
                                      $('adultPrevious').onclick=()=>navigateCandidate(-1);
                                      $('adultNext').onclick=()=>navigateCandidate(1);
                                      window.__albionGoogleImageResult=function(url,returnedId){
                                        if(returnedId!==requestId)return;
                                        mediaCandidates=url?[url]:[];
                                        if(!mediaCandidates.length){result.removeAttribute('src');result.style.display='none';video.pause();video.removeAttribute('src');video.load();video.style.display='none';$('adultStatus').textContent='No results for this exact filter combination. Previous media cleared.';return;}
                                        showCandidate(0);
                                      };
                                      window.__albionGoogleImageCandidates=function(json,returnedId){
                                        if(returnedId!==requestId)return;
                                        try{mediaCandidates=JSON.parse(json)||[];}catch(e){mediaCandidates=[];}
                                        mediaCandidates=mediaCandidates.filter(url=>typeof url==='string'&&/^https:\/\//i.test(url));
                                        if(!mediaCandidates.length){$('adultStatus').textContent='No playable GIF results. Change filters or search again.';return;}
                                        showCandidate(0);
                                      };
                                      if(window.AlbionBridge && window.AlbionBridge.searchGoogleImage) window.AlbionBridge.searchGoogleImage('ALBION_ADULT|'+domain+'|'+query,mode,requestId);
                                      else { $('adultStatus').textContent='Поиск недоступен: Android-мост не подключён.'; }
                                    };
                                    return imagePage;
                                }
                                function showRequestedPage() {
                                    attempts++;
                                    if (page === 'image') {
                                        const imagePage = ensureImagePage();
                                        if (window.__albionHomelessMode) {
                                            window.__albionHomelessMode = false;
                                            const title = imagePage.querySelector('h2');
                                            if (title) title.textContent = 'Бомжихи · постановочный roleplay · 18+';
                                            const tags = imagePage.querySelector('#adultTags');
                                            const mediaType = imagePage.querySelector('#adultMediaType');
                                            const status = imagePage.querySelector('#adultStatus');
                                            if (tags && !tags.value.trim()) tags.value = 'cosplay';
                                            if (mediaType) mediaType.value = 'gif';
                                            if (status) status.textContent = 'Поиск постановочного контента с совершеннолетними участниками. Для видео выбери GIF / video.';
                                        }
                                        if (typeof window.__albionShowPage === 'function') {
                                            try { window.__albionShowPage('image'); } catch(e) {}
                                        }
                                        document.querySelectorAll('body > *').forEach(function(el) {
                                            if (el !== imagePage && el.id !== 'albionTopTabs' &&
                                                el.id !== 'albionNativeNavigation') el.style.display = 'none';
                                        });
                                        imagePage.style.setProperty('display','block','important');
                                        imagePage.style.visibility='visible';
                                        imagePage.style.opacity='1';
                                        imagePage.scrollTop=0;
                                        return;
                                    }
                                    if (typeof window.__albionShowPage === 'function') {
                                        window.__albionShowPage(page);
                                        return;
                                    }
                                    if (page === 'pvp') {
                                        const kb=document.getElementById('killboardTab');
                                        if(kb){document.querySelectorAll('body > *').forEach(el=>{if(el!==kb&&el.id!=='albionTopTabs'&&el.id!=='albionNativeNavigation')el.style.display='none';});kb.style.display='block';return;}
                                    }
                                    if (page === 'craft') {
                                        const image=document.getElementById('albionRandomImagePage');
                                        if(image) image.style.display='none';
                                        const kb=document.getElementById('killboardTab');
                                        if(kb) kb.style.display='none';
                                        const main=document.querySelector('main')||document.querySelector('.container');
                                        if(main) main.style.display='block';
                                    }
                                    if (attempts < 50) setTimeout(showRequestedPage, 100);
                                }
                                showRequestedPage();
                            })();
                        """.trimIndent(), null)
                    }
                }
            }
            buttons[page] = button
            bar.addView(button, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                setMargins(dp(3), 0, dp(3), 0)
            })
        }

        addTab("Калькулятор", "craft")
        addTab("Киллборд", "pvp")
        addTab("Картинка", "image")
        addTab("Бомжихи", "homeless")
        selectPage("image")
        return bar
    }

    private fun injectAnimeTheme(target: WebView) {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 900 1200">
<defs><linearGradient id="skin" x2="1" y2="1"><stop stop-color="#e6c5ad"/><stop offset="1" stop-color="#55403d"/></linearGradient><linearGradient id="hair" x2="1" y2="1"><stop stop-color="#d0ccc4"/><stop offset=".5" stop-color="#737a7d"/><stop offset="1" stop-color="#20272d"/></linearGradient><linearGradient id="coat" x2="0" y2="1"><stop stop-color="#656457"/><stop offset="1" stop-color="#10171c"/></linearGradient><filter id="blur"><feGaussianBlur stdDeviation="24"/></filter></defs>
<rect width="900" height="1200" fill="#080d13"/><ellipse cx="600" cy="500" rx="330" ry="470" fill="#98705f" opacity=".3" filter="url(#blur)"/>
<path d="M230 1200Q140 850 190 500Q140 170 390 60Q650 -40 790 220Q890 530 800 1200Z" fill="url(#hair)"/>
<path d="M300 410Q275 210 440 150Q600 95 690 250Q750 390 670 570Q610 700 470 690Q325 650 300 410Z" fill="url(#skin)"/>
<path d="M265 420Q220 160 420 70Q620 -25 750 180Q780 270 730 410Q680 260 625 245Q570 150 500 205Q410 155 350 310Z" fill="url(#hair)"/>
<path d="M320 280Q250 480 345 650Q240 610 225 440Q230 220 370 120Z" fill="#c0bdb5" opacity=".7"/><path d="M650 190Q780 350 700 630L625 730Q690 480 620 330Z" fill="#444b50"/>
<path d="M365 395Q410 355 455 395M535 385Q580 345 625 390" fill="none" stroke="#51413e" stroke-width="13" stroke-linecap="round"/><path d="M375 430Q410 405 447 432Q410 455 375 430ZM540 420Q580 398 615 422Q580 448 540 420Z" fill="#e0cbbd"/><ellipse cx="412" cy="430" rx="10" ry="14" fill="#252526"/><ellipse cx="578" cy="420" rx="10" ry="14" fill="#252526"/>
<path d="M495 435Q465 510 500 530" fill="none" stroke="#795c53" stroke-width="10"/><path d="M455 575Q505 602 552 568" fill="none" stroke="#634641" stroke-width="12"/>
<path d="M210 710Q330 650 450 680Q590 635 730 710Q850 850 900 1200H70Q110 880 210 710Z" fill="url(#coat)"/><path d="M350 675Q420 650 490 700L560 1200H245Q300 900 350 675Z" fill="#6d6259"/><path d="M275 720Q360 680 420 725L490 920L350 1010L205 830Z" fill="#444941"/><path d="M610 700Q700 670 770 770L690 1000L530 900Z" fill="#343b3b"/>
<g stroke="#c3d8e3" stroke-width="4" opacity=".28"><path d="M0 0L900 1200M90 0L650 1200M250 0L800 1200M480 0L900 900M700 0L250 1200M850 0L400 1200M120 0L0 420M820 0L620 590M540 0L350 530M900 170L720 700"/></g><g fill="#d9e7ed" opacity=".55"><circle cx="330" cy="300" r="7"/><circle cx="470" cy="360" r="6"/><circle cx="615" cy="310" r="8"/><circle cx="390" cy="560" r="6"/><circle cx="560" cy="650" r="8"/></g><path d="M0 1040Q250 990 480 1080T900 1040V1200H0Z" fill="#05090e" opacity=".55"/>
</svg>""".trimIndent()
        val css = "document.body.style.backgroundImage='url(data:image/svg+xml;charset=utf-8," + java.net.URLEncoder.encode(svg, "UTF-8") + "')"
        target.evaluateJavascript(css, null)
    }


    private fun enqueueWebDownload(url: String?, userAgent: String?, contentDisposition: String?, mimeType: String?) {
        if (url.isNullOrBlank()) return
        try {
            val uri = android.net.Uri.parse(url)
            if (uri.scheme != "https" && uri.scheme != "http") {
                android.widget.Toast.makeText(this, "Этот тип ссылки нужно сохранить через кнопку загрузки страницы", android.widget.Toast.LENGTH_LONG).show()
                return
            }
            val fileName = android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType)
                .replace(Regex("[\\\\/:*?\\"<>|]"), "_").take(120)
            val request = android.app.DownloadManager.Request(uri).apply {
                setTitle(fileName)
                setDescription("Загрузка видео/файла")
                setMimeType(mimeType)
                setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, fileName)
                setAllowedOverMetered(true)
                setAllowedOverRoaming(true)
                addRequestHeader("User-Agent", userAgent ?: android.webkit.WebSettings.getDefaultUserAgent(this@MainActivity))
                android.webkit.CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }?.let {
                    addRequestHeader("Cookie", it)
                }
            }
            val manager = getSystemService(DOWNLOAD_SERVICE) as android.app.DownloadManager
            manager.enqueue(request)
            android.widget.Toast.makeText(this, "Загрузка началась: $fileName", android.widget.Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, "Не удалось начать загрузку: ${e.message ?: "ошибка"}", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun installBlobDownloadHandler(target: WebView) {
        val script = """
            (function(){
              if(window.__albionBlobDownloadHook) return;
              window.__albionBlobDownloadHook=true;
              document.addEventListener('click',function(ev){
                var a=ev.target && ev.target.closest ? ev.target.closest('a') : null;
                if(!a) return;
                var href=a.href || a.getAttribute('href') || '';
                if(!/^blob:/i.test(href) || !(a.hasAttribute('download') || /download/i.test(a.textContent||''))) return;
                ev.preventDefault(); ev.stopImmediatePropagation();
                var name=a.getAttribute('download') || 'albion-video';
                fetch(href).then(function(r){return r.blob();}).then(function(blob){
                  var reader=new FileReader();
                  reader.onload=function(){
                    var data=String(reader.result||'').split(',')[1]||'';
                    if(window.AlbionBridge && window.AlbionBridge.saveDownloadedBlob){
                      window.AlbionBridge.saveDownloadedBlob(data,blob.type||'application/octet-stream',name);
                    } else { alert('Сохранение недоступно: нет связи с Android.'); }
                  };
                  reader.onerror=function(){alert('Не удалось подготовить файл к сохранению.');};
                  reader.readAsDataURL(blob);
                }).catch(function(){alert('Не удалось получить видео для сохранения.');});
              },true);
            })();
        """.trimIndent()
        target.evaluateJavascript(script, null)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = android.graphics.Color.rgb(18, 5, 22)
        window.navigationBarColor = android.graphics.Color.rgb(8, 3, 14)

        googleSearchWebView = WebView(this).apply {
            alpha = 0.01f
            isClickable = false
            isFocusable = false
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                // Keep every search result, image preview and GIF navigation inside this WebView.
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: android.webkit.WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return true
                    return when (uri.scheme?.lowercase()) {
                        "http", "https" -> false
                        "about" -> uri.toString() != "about:blank"
                        else -> true
                    }
                }

                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    val uri = runCatching { android.net.Uri.parse(url ?: return true) }.getOrNull()
                        ?: return true
                    return when (uri.scheme?.lowercase()) {
                        "http", "https" -> false
                        "about" -> uri.toString() != "about:blank"
                        else -> true
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (view === googleSearchWebView) {
                        val requestId = activeGoogleSearchRequest
                        googleSearchAttempt = 0
                        view.evaluateJavascript("window.__albionMediaType=" + org.json.JSONObject.quote(activeMediaType), null)
                        googleSearchHandler.postDelayed({
                            if (requestId == activeGoogleSearchRequest && view != null) {
                                extractGoogleImageCandidates(view, requestId)
                            }
                        }, 1800)
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: android.webkit.WebResourceRequest?,
                    error: android.webkit.WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        sendGoogleImageResult("", activeGoogleSearchRequest)
                    }
                }
            }
            addJavascriptInterface(GoogleImageBridge(), "GoogleImageBridge")
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                loadsImagesAutomatically = true
                blockNetworkImage = false
                cacheMode = WebSettings.LOAD_NO_CACHE
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                loadsImagesAutomatically = true
                blockNetworkImage = false
                mediaPlaybackRequiresUserGesture = false
                userAgentString = WebSettings.getDefaultUserAgent(this@MainActivity)
            }
        }

        webView = WebView(this).apply {
            setBackgroundColor(android.graphics.Color.rgb(11, 18, 32))
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (view != null && url == "file:///android_asset/index.html") {
                        installBlobDownloadHandler(view)
                        try {
                            val recipeData = assets.open("enchanted-recipes.json").bufferedReader().use { it.readText() }
                            view.evaluateJavascript("window.albionEnchantedRecipes = $recipeData;\n$enhancements", null)
                            injectAnimeTheme(view)
                        } catch (error: Exception) {
                            view.evaluateJavascript(enhancements, null)
                            injectAnimeTheme(view)
                        }
                    }
                }
            }
            webChromeClient = WebChromeClient()
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                loadsImagesAutomatically = true
                blockNetworkImage = false
                mediaPlaybackRequiresUserGesture = false
                cacheMode = WebSettings.LOAD_DEFAULT
                allowFileAccess = true
                allowContentAccess = false
                allowFileAccessFromFileURLs = true
                allowUniversalAccessFromFileURLs = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
            }
        }

        val container = FrameLayout(this)
        container.addView(googleSearchWebView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ).apply { topMargin = dp(76) })
        container.addView(webView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ).apply { topMargin = dp(76) })
        val navigationWidth = minOf(dp(440), resources.displayMetrics.widthPixels - dp(24))
        nativeNavigationBar = createNativeNavigation()
        container.addView(nativeNavigationBar, FrameLayout.LayoutParams(
            navigationWidth, dp(60), Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply { topMargin = dp(7) })
        searchResultsBackButton = Button(this).apply {
            text = "← К генератору"
            isAllCaps = false
            textSize = 14f
            visibility = View.GONE
            backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.rgb(217, 173, 85))
            setTextColor(android.graphics.Color.rgb(23, 32, 51))
            setOnClickListener { hideAdultSearchResults() }
        }
        container.addView(searchResultsBackButton, FrameLayout.LayoutParams(
            dp(210), dp(46), Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply { topMargin = dp(78) })
        setContentView(container)
        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            enqueueWebDownload(url, userAgent, contentDisposition, mimeType)
        }
        googleSearchWebView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            enqueueWebDownload(url, userAgent, contentDisposition, mimeType)
        }
        webView.addJavascriptInterface(AlbionBridge(), "AlbionBridge")
        webView.loadUrl("file:///android_asset/index.html")
    }

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() {
        if (showingAdultSearchResults) {
            hideAdultSearchResults()
        } else if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        if (::googleSearchWebView.isInitialized) {
            googleSearchWebView.apply {
                stopLoading()
                loadUrl("about:blank")
                clearHistory()
                removeAllViews()
                destroy()
            }
        }
        if (::webView.isInitialized) {
            webView.apply {
                stopLoading()
                loadUrl("about:blank")
                clearHistory()
                removeAllViews()
                destroy()
            }
        }
        super.onDestroy()
    }
}
