package io.github.grapedjuice.ytmrs.ui.transfer

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class YouTubePlaylistsTest {
    private val requests = mutableListOf<Request>()
    private val list = YouTubeList("PL+a&b", "Trip", 5)

    private fun reader(vararg pages: Pair<Int, String>): YouTubePlaylists {
        val answers = pages.iterator()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val (code, body) = answers.next()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture").body(body.toResponseBody()).build()
        }.build()
        return YouTubePlaylists(client, "test-token")
    }

    @Test
    fun listsOnlyOwnedPlaylistsAndKeepsTheTokenOutOfUrls() = runBlocking {
        val result = reader(
            200 to """{"nextPageToken":"a+/=&","items":[{"id":"one","snippet":{"title":"First"},"contentDetails":{"itemCount":7}}]}""",
            200 to """{"items":[{"id":"one","snippet":{"title":"First"},"contentDetails":{"itemCount":7}},{"id":"two","snippet":{"title":"Second"}}]}""",
        ).mine()
        assertEquals(listOf("First", "Second"), result.map { it.title })
        assertEquals(7, result.first().count)
        assertEquals("a+/=&", requests.last().url.queryParameter("pageToken"))
        for (request in requests) {
            assertEquals("GET", request.method)
            assertEquals("https", request.url.scheme)
            assertEquals("www.googleapis.com", request.url.host)
            assertEquals("/youtube/v3/playlists", request.url.encodedPath)
            assertEquals("true", request.url.queryParameter("mine"))
            assertEquals("Bearer test-token", request.header("Authorization"))
            assertFalse(request.url.toString().contains("test-token"))
        }
    }

    @Test
    fun previewKeepsOrderAndSkipsMissingOwnersBadIdsAndRepeatedVideos() = runBlocking {
        val first = """{"snippet":{"resourceId":{"videoId":"abcdefghijk"},"title":"First","videoOwnerChannelTitle":"A"}}"""
        val second = """{"snippet":{"resourceId":{"videoId":"123456789_-"},"title":"Second","videoOwnerChannelTitle":"B"}}"""
        val hidden = """{"snippet":{"resourceId":{"videoId":"xxxxxxxxxxx"},"title":"Private"}}"""
        val preview = reader(
            200 to """{"items":[$first,$hidden],"nextPageToken":"next"}""",
            200 to """{"items":[$first,${first.replace("abcdefghijk", "bad")},$second]}""",
        ).preview(list)
        assertEquals(listOf("abcdefghijk", "123456789_-"), preview.tracks.map { it.id })
        assertEquals(3, preview.skipped)
        assertEquals(list.title, preview.title)
        assertEquals("/youtube/v3/playlistItems", requests.last().url.encodedPath)
        assertEquals(list.id, requests.last().url.queryParameter("playlistId"))
        assertEquals("next", requests.last().url.queryParameter("pageToken"))
    }

    @Test
    fun refusesToPreviewAPartialPlaylist() {
        val first = """{"snippet":{"resourceId":{"videoId":"abcdefghijk"},"title":"First","videoOwnerChannelTitle":"A"}}"""
        for (code in listOf(302, 401, 403, 500)) {
            val error = assertThrows(YouTubeFailure::class.java) {
                runBlocking {
                    reader(200 to """{"items":[$first],"nextPageToken":"next"}""", code to "private response").preview(list)
                }
            }
            assertEquals(code, error.code)
            assertFalse(error.message.orEmpty().contains("private response"))
        }
    }

    @Test
    fun stopsOnRepeatedCursorOrMissingItems() {
        val repeated = 200 to """{"items":[],"nextPageToken":"loop"}"""
        assertThrows(IOException::class.java) { runBlocking { reader(repeated, repeated).mine() } }
        assertEquals(2, requests.size)
        assertThrows(IOException::class.java) { runBlocking { reader(200 to "{}").mine() } }
        assertTrue(runBlocking { reader(200 to """{"items":[]}""").mine().isEmpty() })
    }
}
