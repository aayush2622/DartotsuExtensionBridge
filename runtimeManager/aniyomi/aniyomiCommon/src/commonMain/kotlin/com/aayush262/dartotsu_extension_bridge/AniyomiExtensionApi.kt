package com.aayush262.dartotsu_extension_bridge

import androidx.core.net.toUri
import com.aayush262.dartotsu_extension_bridge.aniyomi.AnimeSourceMethods
import com.aayush262.dartotsu_extension_bridge.aniyomi.AniyomiSourceMethods
import com.aayush262.dartotsu_extension_bridge.aniyomi.AniyomiExtensionManager
import com.aayush262.dartotsu_extension_bridge.aniyomi.MangaSourceMethods
import com.aayush262.dartotsu_extension_bridge.common.ExtensionBridgeApi
import com.aayush262.dartotsu_extension_bridge.network.Network
import com.google.gson.Gson
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.doubleOrNull
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import okio.ByteString.Companion.toByteString
import java.util.concurrent.ConcurrentHashMap
import kotlin.collections.component1
import kotlin.collections.component2
import kotlin.collections.plus
import kotlin.collections.toMap


expect object AniyomiPlatformInit {
    fun initializeAndroid(context: Any)
    fun initializeDesktop(basePath: String)

    suspend fun saveSourcePreference(sourceId: String, key: String, value: String?): Boolean

    suspend fun getPreference(sourceId: String, isAnime: Boolean): String
}

class AniyomiExtensionApi : ExtensionApi, ExtensionBridgeApi {


    override fun initializeAndroid(context: Any) = AniyomiPlatformInit.initializeAndroid(context)

    override fun initializeDesktop(basePath: String) {
        AniyomiPlatformInit.initializeDesktop(basePath)
        initialize(CustomMethods())
    }

    override fun initClient(data: String) {
        Network.configure(data)
        Injekt.get<NetworkHelper>().rebuildClient()
    }

    private fun media(sourceId: String, isAnime: Boolean) = if (isAnime) AnimeSourceMethods(sourceId)
    else MangaSourceMethods(sourceId)

    private val gson = Gson()

    private fun encode(data: Any?): String = gson.toJson(data)

    @Suppress("UNCHECKED_CAST")
    private fun decode(json: String): Map<String, Any?> = gson.fromJson(json, Map::class.java) as Map<String, Any?>

    override suspend fun getInstalledAnimeExtensions(path: String?): String {
        path ?: return "[]"

        val result = withContext(Dispatchers.IO) {
            Injekt.get<AniyomiExtensionManager>().fetchInstalledAnimeExtensions(path).flatMap { (ext, apkPath) ->
                    ext.sources.map { source ->
                        mapOf(
                            "id" to source.id,
                            "name" to source.name,
                            "baseUrl" to (source as? AnimeHttpSource)?.baseUrl.orEmpty(),
                            "lang" to source.lang,
                            "isNsfw" to ext.isNsfw,
                            "iconUrl" to ext.iconUrl,
                            "version" to ext.versionName,
                            "pkgName" to ext.pkgName,
                            "apkPath" to apkPath,
                            "itemType" to 1,
                            "isShared" to ext.isShared,
                            "isTorrent" to ext.isTorrent,
                        )
                    }
                }
        }

        val nameCounts = result.groupingBy { it["name"] }.eachCount()

        return encode(
            result.map { item ->
                val name = item["name"] as String
                val lang = item["lang"] as String

                if (nameCounts[name]!! > 1) {
                    item + ("name" to "$name ($lang)")
                } else {
                    item
                }
            },
        )
    }

    override suspend fun getInstalledMangaExtensions(path: String?): String {
        path ?: return "[]"

        val result = withContext(Dispatchers.IO) {
            Injekt.get<AniyomiExtensionManager>().fetchInstalledMangaExtensions(path).flatMap { (ext, apkPath) ->
                    ext.sources.map { source ->
                        mapOf(
                            "id" to source.id,
                            "name" to source.name,
                            "baseUrl" to (source as? HttpSource)?.baseUrl.orEmpty(),
                            "lang" to source.lang,
                            "isNsfw" to ext.isNsfw,
                            "iconUrl" to ext.iconUrl,
                            "version" to ext.versionName,
                            "pkgName" to ext.pkgName,
                            "apkPath" to apkPath,
                            "itemType" to 0,
                            "isShared" to ext.isShared
                        )
                    }
                }
        }

        val nameCounts = result.groupingBy { it["name"] }.eachCount()

        return encode(
            result.map { item ->
                val name = item["name"] as String
                val lang = item["lang"] as String

                if (nameCounts[name]!! > 1) {
                    item + ("name" to "$name ($lang)")
                } else {
                    item
                }
            },
        )
    }

    override suspend fun getPopular(sourceId: String, isAnime: Boolean, page: Int): String {
        val res = withContext(Dispatchers.IO) {
            media(sourceId, isAnime).getPopular(page)
        }

        return encode(
            mapOf(
                "list" to res.animes.map { it.toMap() }, "hasNextPage" to res.hasNextPage
            )
        )
    }

    override suspend fun getLatestUpdates(sourceId: String, isAnime: Boolean, page: Int): String {
        val res = withContext(Dispatchers.IO) {
            media(sourceId, isAnime).getLatestUpdates(page)
        }

        return encode(
            mapOf(
                "list" to res.animes.map { it.toMap() }, "hasNextPage" to res.hasNextPage
            )
        )
    }

    override suspend fun search(
        sourceId: String, isAnime: Boolean, query: String, page: Int, filters: String
    ): String {
        val res = withContext(Dispatchers.IO) {
            media(sourceId, isAnime).getSearchResults(query, page, filters)
        }

        return encode(
            mapOf(
                "list" to res.animes.map { it.toMap() }, "hasNextPage" to res.hasNextPage
            )
        )
    }

    override suspend fun getSupportedTrackers(sourceId: String, isAnime: Boolean): String =
        withContext(Dispatchers.IO) {
            encode(media(sourceId, isAnime).getSupportedTrackers())
        }

    override suspend fun searchByTracker(
        sourceId: String, isAnime: Boolean, tracker: String, externalId: String, page: Int
    ): String {
        val res = withContext(Dispatchers.IO) {
            media(sourceId, isAnime).getByTrackerId(tracker, externalId, page)
        }

        return encode(
            mapOf(
                "list" to res.animes.map { it.toMap() }, "hasNextPage" to res.hasNextPage
            )
        )
    }

    override suspend fun getFilterList(sourceId: String, isAnime: Boolean): String =
        withContext(Dispatchers.IO) { media(sourceId, isAnime).getFilterListJson() }


    private val inFlightDetails = ConcurrentHashMap<String, Deferred<String>>()

    // Two near-simultaneous getDetail calls for the same manga/anime (e.g. a
    // progress-sync call racing the detail screen) used to fire two concurrent
    // native getMangaUpdate/getAnimeDetails calls - some multisrc sources
    // (MangaThemesia, Madara) guard against exactly that and throw. Share one
    // in-flight call across duplicate requests instead.
    override suspend fun getDetail(
        sourceId: String, isAnime: Boolean, media: String
    ): String {
        val mediaMap: Map<String, Any?> = decode(media)
        val key = "$sourceId|$isAnime|${mediaMap["url"]}"

        return coroutineScope {
            val deferred = inFlightDetails.computeIfAbsent(key) {
                async(Dispatchers.IO) { doGetDetail(sourceId, isAnime, mediaMap) }
            }
            deferred.invokeOnCompletion { inFlightDetails.remove(key, deferred) }
            deferred.await()
        }
    }

    private suspend fun doGetDetail(
        sourceId: String, isAnime: Boolean, mediaMap: Map<String, Any?>
    ): String {
        val anime = SAnime.create().apply {
            title = mediaMap["title"] as String
            url = mediaMap["url"] as String
            thumbnail_url = mediaMap["thumbnail_url"] as? String
            description = mediaMap["description"] as? String
            artist = mediaMap["artist"] as? String
            author = mediaMap["author"] as? String
            genre = mediaMap["genre"] as? String
        }

        val mediaSource = media(sourceId, isAnime)
        val data = mediaSource.getDetails(anime)
        val details = data.first
        val episodes = data.second
        val result = mapOf(
            "title" to anime.title,
            "url" to anime.url,
            "cover" to anime.thumbnail_url,
            "artist" to details.artist,
            "author" to details.author,
            "description" to details.description,
            "genre" to details.getGenres(),
            "status" to details.status,
            "episodes" to episodes.map {
                mapOf(
                    "name" to it.name, "url" to it.url, "date_upload" to it.date_upload, "episode_number" to it.episode_number, "scanlator" to it.scanlator, "thumbnail" to it.preview_url, "memo" to it.memo.toGsonValue()
                )
            })

        return encode(result)
    }


    override suspend fun getVideoList(
        sourceId: String, isAnime: Boolean, episode: String
    ): String = withContext(Dispatchers.IO) {

        val epMap = decode(episode)

        val ep = SEpisode.create().apply {
            name = epMap["name"] as String
            url = epMap["url"] as String
            episode_number = (epMap["episode_number"] as? String)?.toFloatOrNull() ?: 0f
            scanlator = epMap["scanlator"] as? String
            preview_url = epMap["thumbnail"] as? String
            date_upload = (epMap["date_upload"] as? String)?.toLongOrNull() ?: 0L
            memo = epMap["memo"].toJsonObjectOrEmpty()
        }

        val result = media(sourceId, isAnime).getVideoList(ep).map {
            mapOf("title" to it.videoTitle, "url" to it.videoUrl, "quality" to it.resolution, "hoster" to (it.memo["hoster"] as? kotlinx.serialization.json.JsonPrimitive)?.content, "headers" to it.headers?.toMap(), "subtitles" to it.subtitleTracks.map { t ->
                mapOf("file" to t.url, "label" to t.lang)
            }, "audios" to it.audioTracks.map { t ->
                mapOf("file" to t.url, "label" to t.lang)
            }, "timestamps" to it.timestamps.map { t ->
                mapOf(
                    "name" to t.name, "startTime" to t.start, "endTime" to t.end
                )
            })
        }

        return@withContext encode(result)
    }

    override suspend fun getPageList(sourceId: String, isAnime: Boolean, episode: String): String {
        val epMap: Map<String, Any?> = decode(episode)

        val chapter = SChapter.create().apply {
            name = epMap["name"] as String
            url = epMap["url"] as String
            scanlator = epMap["scanlator"] as? String
            date_upload = (epMap["date_upload"] as? String)?.toLongOrNull() ?: 0L
            chapter_number = (epMap["episode_number"] as? String)?.toFloatOrNull() ?: -1f
            memo = epMap["memo"].toJsonObjectOrEmpty()
        }
        val source = media(sourceId, isAnime)

        val pages = withContext(Dispatchers.IO) {
            source.getPageList(chapter)
        }

        return encode(pages.map { source.pagePayload(it) })
    }

    override suspend fun getPageImage(sourceId: String, isAnime: Boolean, page: String): String {
        val map = decode(page)
        val image = Page(
            index = (map["index"] as? Number)?.toInt() ?: 0,
            url = map["url"] as? String ?: "",
            imageUrl = map["imageUrl"] as? String,
        )
        val bytes = media(sourceId, isAnime).fetchImage(image)
        return encode(mapOf("data" to bytes.toByteString().base64()))
    }

    private fun AniyomiSourceMethods.pagePayload(page: Page): Map<String, Any> {
        val image = page.imageUrl?.takeIf { it.isNotEmpty() } ?: error("Page ${page.number} has no image url")
        val request = runCatching { imageRequestOf(page) }.getOrNull()
        val base = baseUrl.orEmpty()
        val headers = LinkedHashMap<String, String>()
        request?.headers?.forEach { (name, value) -> headers[name] = value }
        if (headers.keys.none { it.equals("Referer", true) }) headers["Referer"] = "$base/"
        if (headers.keys.none { it.equals("Origin", true) }) headers["Origin"] = base

        val out = mutableMapOf<String, Any>(
            "url" to (request?.url?.toString() ?: image),
            "headers" to headers,
        )
        if (fetchesImages()) {
            out["fetch"] = mapOf("index" to page.index, "url" to page.url, "imageUrl" to image)
        }
        return out
    }

    override suspend fun saveSourcePreference(sourceId: String, key: String, value: String?): Boolean {
        return AniyomiPlatformInit.saveSourcePreference(sourceId, key, value)
    }

    override suspend fun getPreference(sourceId: String, isAnime: Boolean): String {
        return AniyomiPlatformInit.getPreference(sourceId, isAnime)
    }
}

private fun SAnime.toMap() = mapOf(
    "title" to title, "url" to url, "cover" to thumbnail_url, "artist" to artist, "author" to author, "description" to description, "genre" to getGenres(), "status" to status
)

fun JsonElement.toGsonValue(): Any? = when (this) {
    is JsonNull -> null
    is JsonPrimitive -> if (isString) content else (booleanOrNull ?: longOrNull ?: doubleOrNull ?: content)
    is JsonArray -> map { it.toGsonValue() }
    is JsonObject -> entries.associate { it.key to it.value.toGsonValue() }
}

fun Any?.toJsonElement(): JsonElement = when (this) {
    null -> JsonNull
    is JsonElement -> this
    is String -> JsonPrimitive(this)
    is Boolean -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    is Map<*, *> -> JsonObject(entries.associate { (k, v) -> k.toString() to v.toJsonElement() })
    is List<*> -> JsonArray(map { it.toJsonElement() })
    else -> JsonPrimitive(toString())
}

fun Any?.toJsonObjectOrEmpty(): JsonObject = toJsonElement() as? JsonObject ?: JsonObject(emptyMap())
