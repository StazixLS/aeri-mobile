package io.github.grapedjuice.ytmrs.ui.transfer

import io.github.grapedjuice.ytmrs.innertube.Link
import io.github.grapedjuice.ytmrs.innertube.Thumb
import io.github.grapedjuice.ytmrs.innertube.Track
import io.github.grapedjuice.ytmrs.innertube.await
import io.github.grapedjuice.ytmrs.innertube.get
import io.github.grapedjuice.ytmrs.innertube.long
import io.github.grapedjuice.ytmrs.innertube.reading
import io.github.grapedjuice.ytmrs.innertube.str
import io.github.grapedjuice.ytmrs.innertube.wholeText
import io.github.grapedjuice.ytmrs.ui.PlaylistOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

internal class YouTubeList(val id: String, val title: String, val count: Int?)
internal class YouTubePreview(val title: String, val tracks: List<Track>, val skipped: Int)
internal class YouTubeFailure(val code: Int) : IOException("YouTube HTTP $code")
internal class TooManyItems : IOException()

/** One import only. The OAuth token never enters the Music session, a URL, a file or a log. */
internal class YouTubePlaylists(client: OkHttpClient, private val token: String) {
    private val http = client.newBuilder().followRedirects(false).build()

    suspend fun mine(): List<YouTubeList> = withContext(Dispatchers.IO) {
        val result = linkedMapOf<String, YouTubeList>()
        pages("playlists", "mine", "true", "id,snippet(title),contentDetails(itemCount)") { item ->
            val id = item["id"].str?.takeIf { it.isNotBlank() } ?: throw IOException()
            val title = item["snippet"]["title"].str?.takeIf { it.isNotBlank() } ?: throw IOException()
            result[id] = YouTubeList(id, title, item["contentDetails"]["itemCount"].long?.toInt())
        }
        result.values.toList()
    }

    /** Preserve playlist order and video IDs. Local playlists only keep the first copy of a video. */
    suspend fun preview(list: YouTubeList): YouTubePreview = withContext(Dispatchers.IO) {
        val tracks = linkedMapOf<String, Track>()
        var skipped = 0
        val fields = "snippet(title,videoOwnerChannelTitle,resourceId(videoId),thumbnails(medium(url,width,height)))"
        pages("playlistItems", "playlistId", list.id, fields) { item ->
            val snippet = item["snippet"]
            val id = snippet["resourceId"]["videoId"].str
            val title = snippet["title"].str
            val owner = snippet["videoOwnerChannelTitle"].str
            // Deleted and inaccessible videos lack the owner. Avoid matching localized placeholders.
            if (id == null || !VIDEO_ID.matches(id) || id in tracks || title.isNullOrBlank() || owner.isNullOrBlank()) {
                skipped++
            } else {
                val image = snippet["thumbnails"]["medium"]
                val thumb = image["url"].str?.takeIf { it.startsWith("https://i.ytimg.com/") }?.let {
                    Thumb(it, image["width"].long?.toInt() ?: 320, image["height"].long?.toInt() ?: 180)
                }
                tracks[id] = Track(id, title, listOf(Link(owner)), thumbs = listOfNotNull(thumb), video = true)
            }
        }
        YouTubePreview(list.title, tracks.values.toList(), skipped)
    }

    private suspend fun pages(path: String, filter: String, value: String, fields: String, take: (JsonElement) -> Unit) {
        val url = "https://www.googleapis.com/youtube/v3/$path".toHttpUrl().newBuilder()
            .addQueryParameter("part", if (path == "playlists") "snippet,contentDetails" else "snippet")
            .addQueryParameter(filter, value)
            .addQueryParameter("maxResults", "50")
            .addQueryParameter("fields", "nextPageToken,items($fields)")
        val seen = mutableSetOf<String>()
        var count = 0
        // Bound both the number of requests and the data kept for the preview. Never save a partial read.
        repeat(100) {
            val request = Request.Builder().url(url.build()).header("Authorization", "Bearer $token").build()
            val call = http.newCall(request)
            val page = call.await(15_000).use { response ->
                if (!response.isSuccessful) throw YouTubeFailure(response.code)
                Json.parseToJsonElement(call.reading { response.body.wholeText() })
            }
            val items = page["items"] as? JsonArray ?: throw IOException()
            count += items.size
            if (count > PlaylistOps.MAX_SONGS) throw TooManyItems()
            items.forEach(take)
            val next = page["nextPageToken"] ?: return
            val cursor = next.str?.takeIf { it.isNotBlank() && seen.add(it) } ?: throw IOException()
            url.setQueryParameter("pageToken", cursor)
        }
        throw TooManyItems()
    }

    private companion object {
        val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    }
}
