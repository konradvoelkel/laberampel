@file:OptIn(ExperimentalMaterial3Api::class)

package com.example.laberampel

import android.annotation.SuppressLint
import android.webkit.WebView
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/** The top bar every secondary screen shares: its own title and the way back. */
@Composable
private fun BackTopAppBar(title: String, onBack: () -> Unit) {
    TopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    painter = painterResource(R.drawable.ic_back_24),
                    contentDescription = stringResource(R.string.navigate_up),
                )
            }
        },
    )
}

/**
 * The screen to hold up before a session (DEVELOPMENT_PLAN.md §32): what the phone is doing and
 * what it is not, in large type, addressed to the people in the room who did not install the app.
 * Pure static text; the words live in `strings.xml` (and `values-de`). Nothing here is
 * interactive on purpose -- this is a notice, not a consent form -- and the address at the end
 * is deliberately not a button (§43): tapping it would take the holder's screen away from the
 * notice they are holding up.
 */
@Composable
fun ForTheRoomScreen(onBack: () -> Unit) {
    Scaffold(topBar = { BackTopAppBar(stringResource(R.string.for_the_room_title), onBack) }) { padding ->
        val titleLarge = MaterialTheme.typography.titleLarge
        val body = titleLarge.copy(lineHeight = titleLarge.lineHeight * 1.15f)
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(top = 16.dp, bottom = 32.dp),
        ) {
            Text(stringResource(R.string.for_the_room_headline), style = MaterialTheme.typography.headlineMedium)
            Text(stringResource(R.string.for_the_room_what), style = body, modifier = Modifier.padding(top = 20.dp))
            Text(
                stringResource(R.string.for_the_room_not_recorded),
                style = body,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 20.dp),
            )
            Text(stringResource(R.string.for_the_room_no_identity), style = body, modifier = Modifier.padding(top = 20.dp))
            Text(stringResource(R.string.for_the_room_rough), style = body, modifier = Modifier.padding(top = 20.dp))
            Text(stringResource(R.string.for_the_room_opt_out), style = body, modifier = Modifier.padding(top = 20.dp))
            Text(
                stringResource(R.string.for_the_room_website),
                style = body,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 20.dp),
            )
        }
    }
}

/**
 * Third-party license notices, shipped inside the app itself rather than only living in the
 * source repository's docs -- several of the bundled components' licenses (Apache-2.0 in
 * particular) expect their attribution notices to travel with distributed copies of the software.
 * [notices] is `assets/open_source_notices.txt`, read by the Activity.
 */
@Composable
fun OpenSourceLicensesScreen(notices: String, onBack: () -> Unit) {
    Scaffold(topBar = { BackTopAppBar(stringResource(R.string.open_source_licenses), onBack) }) { padding ->
        val bodySmall = MaterialTheme.typography.bodySmall
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            SelectionContainer {
                Text(
                    notices,
                    style = bodySmall.copy(lineHeight = bodySmall.lineHeight * 1.15f),
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * "Why share and turns?" (DEVELOPMENT_PLAN.md §34.7): the rationale page, static HTML from
 * `assets/rationale/`, in a WebView with everything switched off that a WebView can switch off.
 * Compose has no WebView of its own, so this is the one [AndroidView] in the app (§46.2).
 *
 * Privacy posture: JavaScript off, network loads blocked, file-system and content-provider access
 * off. `blockNetworkLoads = true` needs no permission -- it is setting it to *false* that requires
 * INTERNET, which this app does not have (§31.4); `file:///android_asset/` is served from the APK
 * regardless of `allowFileAccess`.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun RationaleScreen(assetPath: String, onBack: () -> Unit) {
    Scaffold(topBar = { BackTopAppBar(stringResource(R.string.rationale_title), onBack) }) { padding ->
        AndroidView(
            modifier = Modifier.padding(padding).fillMaxSize(),
            factory = { context ->
                WebView(context).apply {
                    settings.apply {
                        javaScriptEnabled = false
                        blockNetworkLoads = true
                        allowFileAccess = false
                        allowContentAccess = false
                        setGeolocationEnabled(false)
                        domStorageEnabled = false
                        // `databaseEnabled` is deprecated and a no-op since WebSQL left WebView; nothing to switch off.
                    }
                    loadUrl("file:///android_asset/$assetPath")
                }
            },
        )
    }
}
