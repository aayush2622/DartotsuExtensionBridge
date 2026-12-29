package com.aayush262.dartotsu_extension_bridge.cloudStream


import com.aayush262.dartotsu_extension_bridge.logger.Logger
import com.fasterxml.jackson.core.type.TypeReference
import com.lagradost.api.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
private const val TAG = "CloudStreamMethods"
private const val LINK_GRACE_MS = 15_000L
private const val LINK_HARD_MS = 50_000L

private suspend fun collectBounded(
    count: () -> Int,
    onTick: suspend () -> Unit,
    run: suspend () -> Unit,
) = coroutineScope {
    val work = async { run() }
    val started = System.currentTimeMillis()
    var firstAt = 0L
    while (work.isActive) {
        delay(200)
        onTick()
        val now = System.currentTimeMillis()
        if (firstAt == 0L && count() > 0) firstAt = now
        val graceOver = firstAt != 0L && now - firstAt >= LINK_GRACE_MS
        if (graceOver || now - started >= LINK_HARD_MS) {
            Logger.log("loadLinks: returning ${count()} links, stopping the providers that are still running")
            work.cancel()
            break
        }
    }
    if (work.isCancelled) work.join() else work.await()
}

private fun Any?.toRawMap(): Map<String, Any?>? {
    if (this == null) return null
    return try {
                val json = mapper.writeValueAsString(this)
        mapper.readValue(
            json,
            object : TypeReference<Map<String, Any?>>() {}
        )
    } catch (_: Exception) {
        null
    }
}

private fun <T : Any> T?.withExtraData(
    topLevel: Map<String, Any?>,
    usedKeys: Set<String>,
    additionalExtra: Map<String, Any?> = emptyMap()
): Map<String, Any?> {
    if (this == null) return topLevel.toRawMap() ?: topLevel
    val raw = this.toRawMap() ?: emptyMap()
    val extra = raw.filterKeys { it !in usedKeys } + additionalExtra
    val composite = topLevel + mapOf("extraData" to extra)
    return composite.toRawMap() ?: composite
}

private fun isInvalidData(data: String): Boolean {
    return data.isEmpty() || data == "[]" || data == "about:blank"
}

class CloudStreamSourceMethods(val provider: MainAPI) {

    suspend fun search(query: String, page: Int): Map<String, Any?> {
        Logger.log( "Searching on '${provider.name}' for '$query' (page $page)...")
        return try {
            val res = provider.search(query, page)
            if (res == null) {
                Logger.log( "'${provider.name}' returned null search results.")
                return mapOf("list" to emptyList<Any>(), "hasNextPage" to false)
            }
            if (res.items.isEmpty()) {
                Logger.log( "'${provider.name}' search returned 0 items.")
            } else {
                Logger.log( "'${provider.name}' search returned ${res.items.size} items (hasNext = ${res.hasNext}).")
            }
            mapOf(
                "list" to res.items.map { it.toMap() },
                "hasNextPage" to res.hasNext
            )
        } catch (e: Exception) {
            Logger.log("ERROR: '${provider.name}' search failed for query '$query'", e)
            mapOf("list" to emptyList<Any>(), "hasNextPage" to false)
        } catch (_: NotImplementedError) {
            mapOf("list" to emptyList<Any>(), "hasNextPage" to false)
        }
    }

    suspend fun browse(page: Int, index: Int): Map<String, Any?> {
        val entry = provider.mainPage.getOrNull(index) ?: provider.mainPage.firstOrNull()
        if (!provider.hasMainPage || entry == null) return search("", page)
        val request = MainPageRequest(entry.name, entry.data, entry.horizontalImages)
        return try {
            val res = provider.getMainPage(page, request)
            val items = res?.items?.flatMap { it.list }.orEmpty()
            if (items.isEmpty()) return search("", page)
            mapOf(
                "list" to items.distinctBy { it.url }.map { it.toMap() },
                "hasNextPage" to (res?.hasNext ?: false)
            )
        } catch (e: Exception) {
            Logger.log("ERROR: '${provider.name}' main page failed", e)
            search("", page)
        }
    }

    suspend fun getDetails(url: String): Map<String, Any?> {
        val res = provider.load(url) ?: return mapOf(
            "title" to null, "url" to url, "cover" to null,
            "description" to null, "episodes" to emptyList<Any>()
        )

        val episodes: List<Map<String, Any?>> = when (res) {
            is TvSeriesLoadResponse -> episodeMaps(
                res.episodes.dedupeEpisodeListings { it }.map { it to emptyMap<String, Any?>() }
            )
            is AnimeLoadResponse -> episodeMaps(
                res.episodes.flatMap { (key, epList) ->
                    epList.map { it to key }
                }
                    .distinctBy { it.first.data }
                    .dedupeEpisodeListings { it.first }
                    .map { (ep, key) -> ep to mapOf<String, Any?>("episodeGroup" to key) }
            )
            is MovieLoadResponse -> listOf(
                res.withExtraData(
                    mapOf(
                        "name" to res.name,
                        "url" to res.dataUrl,
                        "episodeNumber" to 1.0,
                        "thumbnail" to res.posterUrl,
                        "description" to null,
                        "dateUpload" to null,
                        "scanlator" to null,
                        "filler" to false,
                    ),
                    setOf("name", "dataUrl", "posterUrl", "url"),
                )
            )
            else -> emptyList()
        }

        logEpisodes(res, episodes)

        val topLevel = mapOf(
            "title" to res.name,
            "url" to res.url,
            "cover" to res.posterUrl,
            "description" to res.plot,
            "author" to null,
            "artist" to null,
            "genre" to (res.tags ?: emptyList()),
            "episodes" to episodes.asReversed()
        )
        val usedKeys = setOf("name", "url", "posterUrl", "plot", "tags")
        return res.withExtraData(topLevel, usedKeys)
    }

    private fun logEpisodes(res: LoadResponse, sent: List<Map<String, Any?>>) {
        val raw: List<Episode> = when (res) {
            is TvSeriesLoadResponse -> res.episodes
            is AnimeLoadResponse -> res.episodes.values.flatten()
            else -> return
        }
        fun edge(items: List<String>) = (if (items.size <= 6) items else items.take(3) + "..." + items.takeLast(3)).joinToString(" | ")
        Logger.log(
            "'${provider.name}' details '${res.name}': ${raw.size} episodes from the extension (in its order): " +
                edge(raw.map { "#${it.episode} s${it.season} '${it.name}' date=${it.date}" })
        )
        Logger.log(
            "'${provider.name}' details '${res.name}': sent to the app (reversed): " +
                edge(sent.reversed().map { "#${it["episodeNumber"]}${it["scanlator"]?.let { s -> " [$s]" } ?: ""} '${it["name"]}'" })
        )
    }

    suspend fun loadLinks(
        data: String,
        onBatch: (suspend (List<Map<String, Any?>>) -> Unit)? = null,
    ): List<Map<String, Any?>> {
        Logger.log("loadLinks called with data: $data")
        if (isInvalidData(data)) {
            Logger.log("isInvalidData returned true for: $data")
            return emptyList()
        }
        val links = CopyOnWriteArrayList<Map<String, Any?>>()
        val subtitles = CopyOnWriteArrayList<Map<String, Any?>>()
        var emitted = 0
        suspend fun flush() {
            if (onBatch == null) return
            val snapshot = links.toList()
            if (snapshot.size <= emitted) return
            val batch = snapshot.subList(emitted, snapshot.size)
            emitted = snapshot.size
            onBatch(batch)
        }

        try {
            collectBounded({ links.size }, { flush() }) {
                provider.loadLinks(
                    data,
                    false,
                    { subtitle ->
                        Logger.log("Subtitle found: ${subtitle.url}")
                        subtitles.add(
                            subtitle.withExtraData(
                                mapOf(
                                    "file" to subtitle.url,
                                    "label" to subtitle.lang
                                ),
                                setOf("url", "lang")
                            )
                        )
                    },
                    { link ->
                        Logger.log( "Link found: ${link.url}")
                        links.add(linkToMap(link, subtitles.toList()))
                    }
                )
            }
        } catch (e: Exception) {
            val isJsonError = e.javaClass.name.contains("JsonParseException") ||
                    e.message?.contains("Unrecognized token") == true ||
                    e.message?.contains("was expecting") == true

            if (isJsonError && data.startsWith("http")) {
                val wrapped = "[{\"source\":\"$data\"}]"
                Log.i(TAG, "Retrying loadLinks with wrapped JSON: $wrapped")
                try {
                    provider.loadLinks(
                        wrapped,
                        false,
                        { subtitle ->
                            Logger.log( "Subtitle found (wrapped): ${subtitle.url}")
                            subtitles.add(
                                subtitle.withExtraData(
                                    mapOf(
                                        "file" to subtitle.url,
                                        "label" to subtitle.lang
                                    ),
                                    setOf("url", "lang")
                                )
                            )
                        },
                        { link ->
                            Logger.log( "Link found (wrapped): ${link.url}")
                            links.add(linkToMap(link, subtitles.toList()))
                        }
                    )
                } catch (e2: Exception) {
                    Logger.log( "Wrapped retry failed", e2)
                }
            } else {
                Logger.log("loadLinks failed for $data", e)
            }
        }

        if (links.isEmpty() && data.startsWith("http") && !data.contains("[{") && !data.contains("{\"")) {
            Logger.log( "Smart Fallback: Calling provider.load($data)")
            var smartFallbackSucceeded = false
            try {
                val extractedData = when (val res = provider.load(data)) {
                    is MovieLoadResponse -> res.dataUrl
                    is TvSeriesLoadResponse -> res.episodes.firstOrNull()?.data
                    is AnimeLoadResponse -> res.episodes.values.firstOrNull()?.firstOrNull()?.data
                    else -> null
                }

                if (extractedData != null && !isInvalidData(extractedData) && extractedData != data) {
                    Logger.log("Smart Fallback successful, found dataUrl: $extractedData. Retrying loadLinks...")
                    provider.loadLinks(
                        extractedData,
                        false,
                        { subtitle ->
                            subtitles.add(
                                subtitle.withExtraData(
                                    mapOf("file" to subtitle.url, "label" to subtitle.lang),
                                    setOf("url", "lang")
                                )
                            )
                        },
                        { link ->
                            links.add(linkToMap(link, subtitles.toList()))
                        }
                    )
                    smartFallbackSucceeded = links.isNotEmpty()
                }
            } catch (e: Exception) {
                Logger.log( "Smart Fallback failed for $data — falling through to loadExtractor", e)
            }

            if (!smartFallbackSucceeded && links.isEmpty()) {
                Logger.log( "Final resort: direct loadExtractor for: $data")
                try {
                    loadExtractor(data, "", { }, { link ->
                        links.add(linkToMap(link, emptyList()))
                    })
                } catch (e: Exception) {
                    Logger.log( "Final resort loadExtractor also failed for $data", e)
                }
            }
        }

        flush()
        Logger.log("loadLinks returning ${links.size} links")
        return links
    }

    private fun linkToMap(link: ExtractorLink, subtitles: List<Map<String, Any?>>): Map<String, Any?> {
        val finalHeaders = fixHeaders(link.headers, link.referer)
        val qLabel = qualityLabel(link.quality)
        val baseMap = mutableMapOf<String, Any?>(
            "url" to link.url,
            "title" to if (qLabel.isEmpty()) link.name else "${link.name} ($qLabel)",
            "quality" to qLabel,
            "headers" to finalHeaders,
            "isM3u8" to (link.type == ExtractorLinkType.M3U8),
            "subtitles" to subtitles,
            "name" to link.name,
            "referer" to link.referer,
            "qualityInt" to link.quality,
            "extractorData" to link.extractorData,
            "type" to link.type.ordinal,
            "source" to link.source,
            "isDash" to (link.type == ExtractorLinkType.DASH),
            "audioTracks" to link.audioTracks.map { mapOf("file" to it.url) }
        )

        val usedKeys = mutableSetOf(
            "url", "name", "quality", "headers", "type", "referer",
            "extractorData", "source", "audioTracks"
        )

        if (link is DrmExtractorLink) {
            baseMap["kid"] = link.kid
            baseMap["key"] = link.key
            baseMap["uuid"] = link.uuid.toString()
            baseMap["kty"] = link.kty
            baseMap["keyRequestParameters"] = link.keyRequestParameters
            baseMap["licenseUrl"] = link.licenseUrl
            usedKeys.addAll(listOf("kid", "key", "uuid", "kty", "keyRequestParameters", "licenseUrl"))
        }

        return link.withExtraData(baseMap, usedKeys)
    }

    private fun fixHeaders(headers: Map<String, String>?, linkReferer: String?): Map<String, String> {
        val res = headers?.toMutableMap() ?: mutableMapOf()

        if (res.none { it.key.equals("Referer", ignoreCase = true) } && !linkReferer.isNullOrBlank()) {
            res["Referer"] = linkReferer
        }

        val refererKey = res.keys.find { it.equals("Referer", ignoreCase = true) }
        val referer = refererKey?.let { res[it] }

        if (!referer.isNullOrBlank() && res.none { it.key.equals("Origin", ignoreCase = true) }) {
            try {
                val u = URI(referer)
                res["Origin"] = "${u.scheme}://${u.host}${if (u.port != -1) ":${u.port}" else ""}"
            } catch (_: Exception) {
            }
        }

        return res
    }

    private fun qualityLabel(quality: Int): String = when {
        quality <= 0 || quality == 400 -> ""
        quality >= 2160 -> "4K"
        quality >= 1080 -> "1080p"
        quality >= 720 -> "720p"
        quality >= 480 -> "480p"
        quality >= 360 -> "360p"
        else -> "${quality}p"
    }
}


fun SearchResponse.toMap(): Map<String, Any?> {
    val topLevel = mapOf(
        "title" to name,
        "url" to url,
        "apiName" to apiName,
        "cover" to posterUrl,
        "type" to type?.ordinal,
        "id" to id,
        "quality" to quality?.ordinal,
        "score" to score?.toInt(100)
    )
    val usedKeys = setOf("name", "url", "apiName", "posterUrl", "type", "id", "quality", "score")
    return this.withExtraData(topLevel, usedKeys)
}

/**
 * Number for an episode that has none: its place in the list, counted from
 * the end when the list runs newest first (its dates decrease), so titles
 * and numbers don't end up reversed.
 */
private fun fallbackNumber(list: List<Episode>, index: Int): Int {
    val dates = list.mapNotNull { it.date }
    val newestFirst = dates.size > 1 && dates.first() > dates.last()
    return if (newestFirst) list.size - index else index + 1
}

private fun <T> List<T>.dedupeEpisodeListings(episodeOf: (T) -> Episode): List<T> {
    val seen = LinkedHashMap<String, T>()
    val result = mutableListOf<T>()
    for (item in this) {
        val ep = episodeOf(item)
        val name = ep.name?.trim()
        if (name.isNullOrEmpty()) {
            result += item
            continue
        }
        val key = "$name|${ep.date}"
        val existing = seen[key]
        if (existing == null) {
            seen[key] = item
            result += item
        } else if (ep.episode != null && episodeOf(existing).episode == null) {
            val idx = result.indexOf(existing)
            if (idx >= 0) result[idx] = item
            seen[key] = item
        }
    }
    return result
}

private fun seasonLabel(season: Int?): String = when (season) {
    null -> "Other"
    0 -> "Specials"
    else -> "Season $season"
}

/**
 * Episodes of a show with several seasons restart their number every season. They are handed to
 * the app grouped by season (the season name in `scanlator`, the way a manga's scanlators work) so
 * "episode 1" of season 1 and 2 stay two episodes instead of becoming 1.1 and 1.2. Shows whose
 * numbers already run on across seasons are left alone.
 */
private fun episodeMaps(items: List<Pair<Episode, Map<String, Any?>>>): List<Map<String, Any?>> {
    val seasons = items.mapNotNull { it.first.season }.toSet()
    val bySeason = items.groupBy { it.first.season }
    val restarts = seasons.size > 1 && (
        items.any { it.first.episode == null } ||
            bySeason.values
                .flatMap { group -> group.mapNotNull { it.first.episode }.toSet() }
                .let { numbers -> numbers.size != numbers.toSet().size }
        )
    val groups = if (restarts) items.indices.groupBy { items[it].first.season } else mapOf(null to items.indices.toList())
    val out = arrayOfNulls<Map<String, Any?>>(items.size)
    for ((season, indices) in groups) {
        val episodes = indices.map { items[it].first }
        indices.forEachIndexed { position, index ->
            val (ep, extra) = items[index]
            out[index] = episodeToMap(
                ep,
                fallbackNumber(episodes, position),
                extra,
                scanlator = if (restarts) seasonLabel(season) else null,
            )
        }
    }
    return out.map { it!! }
}

fun episodeToMap(
    ep: Episode,
    fallbackNumber: Int,
    additionalExtra: Map<String, Any?> = emptyMap(),
    scanlator: String? = null,
): Map<String, Any?> {
    val rawNum = ep.episode?.toDouble() ?: fallbackNumber.toDouble()
    val topLevel = mapOf(
        "name" to ep.name,
        "url" to ep.data,
        "episodeNumber" to rawNum,
        "thumbnail" to ep.posterUrl,
        "description" to ep.description,
        "dateUpload" to ep.date?.toString(),
        "scanlator" to scanlator,
        "filler" to false,
    )
    val usedKeys = setOf("name", "data", "episode", "posterUrl", "description", "date")
    return ep.withExtraData(topLevel, usedKeys, additionalExtra)
}