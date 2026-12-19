@file:Suppress("PropertyName")

package eu.kanade.tachiyomi.source.model

import kotlinx.serialization.json.JsonObject
import java.io.Serializable
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

interface SChapter : Serializable {

    var url: String

    var name: String

    /**
     * Volume number in string format, validated against
     * `^(?:-?\d+(?:\.\d+)?[a-z]?|nan)$` — e.g. `"1"`, `"1.5"`, `"1a"`, `"-1"`, `"nan"`, or `null`
     * for unnumbered volumes.
     *
     * @since tachiyomix 1.7
     */
    var volume: String?

    /**
     * Chapter number in string format, same grammar as [volume].
     *
     * Replaces the `Float` [chapter_number] from tachiyomix 1.6 and earlier, which is kept as a
     * bridge over this property.
     *
     * @since tachiyomix 1.7
     */
    var number: String?

    /**
     * Scanlation groups credited for this chapter.
     *
     * Replaces the single [scanlator] string from tachiyomix 1.6 and earlier.
     *
     * @since tachiyomix 1.7
     */
    var scanlators: List<String>

    var date_upload: Long

    /**
     * Language of the chapter content as an IETF BCP 47 tag. A `null` value should be treated as
     * [SManga.language].
     *
     * @since tachiyomix 1.7
     */
    var language: String?

    /**
     * Free-form, source-defined note shown alongside the chapter.
     *
     * @since tachiyomix 1.7
     */
    var note: String?

    /**
     * Extra metadata associated with the chapter.
     *
     * The JSON object is not visible to users and intended for internal or source-specific
     * purposes. Apps may define their own namespaced keys (e.g., `"mihon.*"`) for sources to populate.
     *
     * This allows apps to attach and ask for custom information without affecting the visible
     * chapter data.
     *
     * @since tachiyomix 1.6
     */
    var memo: JsonObject

    /**
     * Thumbnail image of the chapter, or `null` if the source has none for it.
     *
     * @since tachiyomix 1.7
     */
    var thumbnail: Thumbnail?

    /**
     * Access state of the chapter: open, unlocked by the user, locked, or scheduled to unlock on
     * its own. A locked chapter may need payment, waiting, authentication, or another action
     * before it can be read. Defaults to [ContentAccess.Open].
     *
     * @see note
     * @since tachiyomix 1.7
     */
    var contentAccess: ContentAccess

    /**
     * Counts for the chapter. Defaults to [Stats] with all counts unknown.
     *
     * @since tachiyomix 1.7
     */
    var stats: Stats

    /**
     * Whether the chapter has background music. Defaults to `false`.
     *
     * @since tachiyomix 1.7
     */
    var hasMusic: Boolean

    /**
     * Numeric view over [number], `-1f` when there is no parseable number.
     *
     * Retained for extensions built against tachiyomix 1.6 and earlier.
     */
    @Deprecated("Use number", ReplaceWith("number"))
    var chapter_number: Float

    /**
     * Single-string view over [scanlators].
     *
     * Retained for extensions built against tachiyomix 1.6 and earlier.
     */
    @Deprecated("Use scanlators", ReplaceWith("scanlators"))
    var scanlator: String?

    fun copyFrom(other: SChapter) {
        name = other.name
        url = other.url
        volume = other.volume
        number = other.number
        scanlators = other.scanlators
        date_upload = other.date_upload
        language = other.language
        contentAccess = other.contentAccess
        note = other.note
        stats = other.stats
        hasMusic = other.hasMusic
        memo = other.memo
        thumbnail = other.thumbnail
    }

    /**
     * Thumbnail image of a chapter.
     *
     * @property url Absolute URL of the image.
     * @property aspectRatio Width divided by height of the image. The app clamps it between `0.5` and `2.0`.
     * @since tachiyomix 1.7
     */
    class Thumbnail(
        val url: String,
        val aspectRatio: Double = 1.0,
    )

    /**
     * Counts for a chapter on the source. A count is `null` if the source does not provide it.
     *
     * @property views Number of times the chapter was viewed or read.
     * @property likes Number of likes the chapter received.
     * @since tachiyomix 1.7
     */
    data class Stats(
        val views: Long? = null,
        val likes: Long? = null,
    )

    sealed interface ContentAccess {
        /** Readable without unlocking. */
        data object Open : ContentAccess

        /** Unlocked by the user. */
        data object Unlocked : ContentAccess

        /** Needs unlocking before it can be read. */
        data object Locked : ContentAccess

        /** Locked, and unlocks on its own at [unlockAt]. */
        @OptIn(ExperimentalTime::class)
        data class Scheduled(val unlockAt: Instant) : ContentAccess
    }

    companion object {
        fun create(): SChapter {
            return SChapterImpl()
        }
    }
}
