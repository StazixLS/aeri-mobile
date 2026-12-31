package io.github.grapedjuice.ytmrs.ui.transfer

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.Scope
import io.github.grapedjuice.ytmrs.R
import io.github.grapedjuice.ytmrs.ui.AppModel
import io.github.grapedjuice.ytmrs.ui.Icons
import io.github.grapedjuice.ytmrs.ui.LocalUi
import io.github.grapedjuice.ytmrs.ui.Route
import io.github.grapedjuice.ytmrs.ui.SheetButton
import io.github.grapedjuice.ytmrs.ui.Ytm
import io.github.grapedjuice.ytmrs.ui.pluralString
import io.github.grapedjuice.ytmrs.ui.settings.Group
import io.github.grapedjuice.ytmrs.ui.settings.NavRow
import io.github.grapedjuice.ytmrs.ui.settings.Panel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive

private const val READ_ONLY = "https://www.googleapis.com/auth/youtube.readonly"
private const val GOOGLE = "com.google"

// Keep the reader only while browsing. No token in the preview, saved state or playlist.
private sealed interface Step {
    class Authorizing : Step
    data object Consent : Step
    class Loading(val reader: YouTubePlaylists, val list: YouTubeList? = null) : Step
    class Picking(val reader: YouTubePlaylists, val lists: List<YouTubeList>) : Step
    class Preview(val list: YouTubePreview) : Step
    class Problem(val message: Int) : Step
}

@Composable
internal fun YouTubeImport(model: AppModel) {
    val context = LocalContext.current
    if (!remember(context) { GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS }) return
    val client = remember(context) { Identity.getAuthorizationClient(context) }
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<Step?>(null) }
    val failed = remember { Step.Problem(R.string.youtube_access_failed) }

    fun granted(result: AuthorizationResult) {
        val token = result.accessToken
        step = if (token.isNullOrBlank() || READ_ONLY !in result.grantedScopes) failed
        else Step.Loading(YouTubePlaylists(model.services.http, token))
    }

    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { reply ->
        if (step != Step.Consent) return@rememberLauncherForActivityResult
        val data = reply.data
        if (reply.resultCode != Activity.RESULT_OK || data == null) {
            step = null
        } else try {
            granted(client.getAuthorizationResultFromIntent(data))
        } catch (_: Exception) {
            step = failed
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { reply ->
        if (reply.resultCode != Activity.RESULT_OK || step != null) return@rememberLauncherForActivityResult
        val name = reply.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        if (name.isNullOrBlank() || reply.data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE) != GOOGLE) {
            step = failed
            return@rememberLauncherForActivityResult
        }
        val attempt = Step.Authorizing()
        step = attempt
        try {
            val request = AuthorizationRequest.builder()
                .setAccount(Account(name, GOOGLE))
                .setRequestedScopes(listOf(Scope(READ_ONLY)))
                .setOptOutIncludingGrantedScopes(true)
                .build()
            client.authorize(request).addOnCompleteListener { task ->
                // A dismissed dialog or a newer import must not receive the old result.
                if (!scope.isActive || step !== attempt) return@addOnCompleteListener
                try {
                    if (task.isCanceled) {
                        step = null
                    } else if (!task.isSuccessful) {
                        step = failed
                    } else {
                        val result = task.result
                        val prompt = result.pendingIntent
                        if (prompt == null) granted(result) else {
                            step = Step.Consent
                            consent.launch(IntentSenderRequest.Builder(prompt).build())
                        }
                    }
                } catch (_: Exception) {
                    step = failed
                }
            }
        } catch (_: RuntimeException) {
            step = failed
        }
    }

    Group(stringResource(R.string.youtube_service)) {
        NavRow(Icons.ListMusic, stringResource(R.string.youtube_import), stringResource(R.string.youtube_detail)) {
            if (step != null) return@NavRow
            try {
                picker.launch(AccountManager.newChooseAccountIntent(null, null, arrayOf(GOOGLE), null, null, null, null))
            } catch (_: RuntimeException) {
                step = failed
            }
        }
    }

    val current = step ?: return
    if (current == Step.Consent) return
    LaunchedEffect(current) {
        if (current !is Step.Loading) return@LaunchedEffect
        val next = try {
            if (current.list == null) {
                val lists = current.reader.mine()
                if (lists.isEmpty()) Step.Problem(R.string.youtube_empty) else Step.Picking(current.reader, lists)
            } else {
                val preview = current.reader.preview(current.list)
                if (preview.tracks.isEmpty()) Step.Problem(R.string.youtube_no_videos) else Step.Preview(preview)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Step.Problem(when (e) {
                is TooManyItems -> R.string.youtube_too_many
                is YouTubeFailure -> if (e.code == 401) R.string.youtube_access_failed else R.string.youtube_refused
                else -> R.string.import_error_offline
            })
        }
        if (step === current) step = next
    }
    Dialog(onDismissRequest = { step = null }) {
        Panel {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.youtube_import), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Ytm.text)
                when (current) {
                    is Step.Picking -> LazyColumn(Modifier.heightIn(max = 350.dp).weight(1f, fill = false)) {
                        items(current.lists, key = { it.id }) { list ->
                            NavRow(Icons.ListMusic, list.title, list.count?.let { pluralString(R.plurals.youtube_videos, it, it) }) {
                                step = Step.Loading(current.reader, list)
                            }
                        }
                    }
                    is Step.Preview -> {
                        val list = current.list
                        Text(list.title, color = Ytm.text, maxLines = 2)
                        Text(stringResource(R.string.youtube_summary, list.tracks.size, list.skipped), color = Ytm.dim)
                    }
                    is Step.Problem -> Text(stringResource(current.message), color = Ytm.text)
                    else -> Text(stringResource(R.string.import_reading), color = Ytm.dim)
                }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SheetButton(stringResource(if (current is Step.Problem) R.string.close else R.string.cancel), false, true) { step = null }
                    if (current is Step.Preview) {
                        SheetButton(stringResource(R.string.youtube_save), true, true) {
                            if (step === current) {
                                step = null
                                val id = model.library.playlists.create(current.list.title, current.list.tracks)
                                ui.go(Route.LocalPlaylist(id))
                            }
                        }
                    }
                }
            }
        }
    }
}
