package dev.pockettts.android.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** A newer version of the app, published as a GitHub release. */
data class AppUpdate(
    val version: String,
    val apkUrl: String,
    val apkBytes: Long,
    /** Checksum GitHub computed when the APK was uploaded. */
    val sha256: String?,
    /** What changed in every release after the installed one, newest first. */
    val notes: List<Notes>,
) {
    data class Notes(val version: String, val text: String)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * The newest version in GitHub's list of releases, if it is newer than [installed]. Drafts,
         * pre-releases and releases whose APK is not there (yet) do not count.
         */
        fun newerThan(installed: String, releases: String): AppUpdate? {
            val mine = version(installed) ?: return null
            val newer = json.decodeFromString(ListSerializer(Release.serializer()), releases)
                .filter { !it.draft && !it.prerelease && it.apk != null }
                .mapNotNull { r -> version(r.tag)?.let { it to r } }
                .filter { (v, _) -> compare(v, mine) > 0 }
                .sortedWith { a, b -> compare(b.first, a.first) }
            val (_, latest) = newer.firstOrNull() ?: return null
            val apk = latest.apk!!
            return AppUpdate(
                latest.name, apk.url, apk.size, apk.digest?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"),
                newer.map { (_, r) -> Notes(r.name, r.body.orEmpty().trim()) },
            )
        }

        /** The numbers of "v1.2.3" or "1.2.3-debug"; null if it is not a version. */
        internal fun version(s: String): List<Int>? =
            Regex("""v?(\d{1,9}(?:\.\d{1,9})*)(?:[-+].*)?""").matchEntire(s.trim())?.let { m -> m.groupValues[1].split('.').map { it.toInt() } }

        internal fun compare(a: List<Int>, b: List<Int>): Int =
            (0 until maxOf(a.size, b.size)).map { a.getOrElse(it) { 0 }.compareTo(b.getOrElse(it) { 0 }) }.firstOrNull { it != 0 } ?: 0
    }

    @Serializable
    private class Release(
        @SerialName("tag_name") val tag: String,
        val body: String? = null,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        val assets: List<Asset> = emptyList(),
    ) {
        val name get() = tag.removePrefix("v")
        /** The same APK is also attached under a fixed name for the website. */
        val apk get() = assets.filter { it.name.endsWith(".apk") && it.state == "uploaded" }
            .let { a -> a.firstOrNull { it.name.endsWith("$tag.apk") } ?: a.firstOrNull() }
    }

    @Serializable
    private class Asset(
        val name: String,
        val size: Long,
        val digest: String? = null,
        val state: String = "uploaded",
        @SerialName("browser_download_url") val url: String,
    )
}
