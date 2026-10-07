package com.example.laberampel

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * Hosts [MainScreen] and does what only an Activity can (DEVELOPMENT_PLAN.md §46.4): binds to
 * [AudioCaptureService] -- a continuous foreground-service capture backbone (§4) that runs the
 * diarization pipeline so a session survives backgrounding -- asks for permissions, holds the
 * window flags, and sends the Intents. Everything the screen shows lives in [MainViewModel].
 */
class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels { MainViewModel.factory(application) }

    private var isBound = false
    private var dimRunnable: Runnable? = null
    private var pendingEnrolmentTile: Int? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            isBound = true
            vm.onServiceConnected((service as AudioCaptureService.LocalBinder).getService())
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            isBound = false
            vm.onServiceDisconnected()
        }
    }

    private val requestPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            // Deliberately the real permission state and not results[RECORD_AUDIO]: only the
            // *missing* permissions are launched, so when the microphone was already granted and
            // POST_NOTIFICATIONS was the only thing asked for, the map has no RECORD_AUDIO entry.
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                // A denied notification permission does not stop a session: the foreground
                // service runs either way, only the Stop action in the shade is gone (§40).
                if (results[Manifest.permission.POST_NOTIFICATIONS] == false) {
                    vm.showSnackbar(R.string.notification_permission_denied)
                }
                startSession()
            } else {
                // Refused (§40): the dialog explains and offers a way forward; the status line
                // carries the same fact once it is dismissed. Once a denial is permanent,
                // shouldShowRequestPermissionRationale is false and only the settings page is left.
                vm.micDenied(canAskAgain = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO))
            }
        }

    private val requestEnrolmentPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val tile = pendingEnrolmentTile ?: return@registerForActivityResult
            pendingEnrolmentTile = null
            if (granted) vm.startEnrolment(tile) else vm.enrolmentPermissionMissing(tile)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // A recreation (rotation): the tile that had the caret gets it back (§41.1); see
        // EnrolmentTilesState.freezeFocusForRestore for the three steps.
        if (savedInstanceState != null) vm.enrolment.armFocusRestore()
        val actions = MainScreenActions(
            onRecordTapped = { if (vm.isSessionRunning) stopSession() else requestPermissionsThenStart() },
            onNewSession = vm::newSession,
            onForTheRoom = { startActivity(Intent(this, ForTheRoomActivity::class.java)) },
            onRationale = { startActivity(Intent(this, RationaleActivity::class.java)) },
            onOpenWebsite = ::openWebsite,
            onOpenLicenses = { startActivity(Intent(this, OpenSourceLicensesActivity::class.java)) },
            onEnrol = ::startEnrolment,
            onAskMicAgain = ::requestPermissionsThenStart,
            onOpenAppSettings = {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            },
        )
        setContent {
            LaberampelTheme {
                MainScreen(vm, actions)
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.events.receiveAsFlow().collect { event ->
                    when (event) {
                        MainEvent.StopSession -> stopSession()
                    }
                }
            }
        }
        // The phone is meant to lie on the table for the whole conversation (§29.4 W3/W4):
        // letting the screen time out hides the very thing people are watching. Cleared on stop so
        // a finished session doesn't hold the screen awake indefinitely.
        lifecycleScope.launch {
            snapshotFlow { vm.isSessionRunning to vm.settings.dimWhileRunning }.collect { (running, _) ->
                if (running) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    scheduleDim()
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    cancelDim()
                    applyScreenBrightness(BRIGHTNESS_OVERRIDE_NONE)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // Before the teardown takes the focus away -- the recreation reads it back through
        // armFocusRestore() in onCreate.
        vm.enrolment.freezeFocusForRestore()
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        // Flags = 0 (no BIND_AUTO_CREATE): binds to the service only if it's already running,
        // which lets the UI recover the right start/stop state after e.g. a rotation without
        // starting a session that wasn't already there.
        val bound = bindService(Intent(this, AudioCaptureService::class.java), connection, 0)
        if (!bound) vm.onNoRunningService()
    }

    override fun onStop() {
        super.onStop()
        if (isBound) {
            unbindService(connection)
            isBound = false
        }
        // Deliberately not stopping the service here: a running session must survive the
        // Activity being backgrounded, per Phase 1's exit criteria.
        vm.detachService()
    }

    private fun requestPermissionsThenStart() {
        // A recording in progress on a tile would hold the microphone the session needs.
        vm.cancelEnrolment()
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            startSession()
        } else {
            requestPermissions.launch(missing.toTypedArray())
        }
    }

    private fun startSession() {
        val intent = vm.buildSessionStart().toIntent(this)
        ContextCompat.startForegroundService(this, intent)
        bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    private fun stopSession() {
        vm.onSessionStopping()
        if (isBound) {
            unbindService(connection)
            isBound = false
        }
        stopService(Intent(this, AudioCaptureService::class.java))
    }

    /** "Say your name" (§34.4): record one tile's seed. Needs the microphone permission, which a
     * session also needs, so asking here is asking early rather than asking more. */
    private fun startEnrolment(tile: Int) {
        if (vm.isSessionRunning) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingEnrolmentTile = tile
            requestEnrolmentPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        vm.startEnrolment(tile)
    }

    /**
     * Tabletop dimming (§29.4 W3): with FLAG_KEEP_SCREEN_ON held for a whole conversation, a phone
     * lying face-up burns its screen at full brightness for 45 minutes. After [DIM_AFTER_MS] of a
     * running session the window's brightness drops -- the percentages stay readable in a
     * normally-lit room -- and any touch brings it back and restarts the timer. Off when no
     * session is running, and skippable in Settings.
     */
    private fun scheduleDim() {
        cancelDim()
        if (!vm.isSessionRunning || !vm.settings.dimWhileRunning) return
        dimRunnable = Runnable { applyScreenBrightness(DIMMED_BRIGHTNESS) }.also {
            window.decorView.postDelayed(it, DIM_AFTER_MS)
        }
    }

    private fun cancelDim() {
        dimRunnable?.let { window.decorView.removeCallbacks(it) }
        dimRunnable = null
    }

    private fun applyScreenBrightness(value: Float) {
        window.attributes = window.attributes.apply { screenBrightness = value }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (window.attributes.screenBrightness != BRIGHTNESS_OVERRIDE_NONE) {
            applyScreenBrightness(BRIGHTNESS_OVERRIDE_NONE)
        }
        scheduleDim()
    }

    /**
     * The app's one link out (§43). `ACTION_VIEW` hands the address to whatever browser the phone
     * has; this process opens no connection, which is why the app can point at its own site and
     * still hold no INTERNET permission (§31.4). A phone with nothing that handles http is rare but
     * real -- a locked-down school or work device -- and a button that does nothing when tapped is
     * the worst of the options; a Toast, because the settings dialog is on top at this moment.
     */
    private fun openWebsite() {
        val intent = Intent(Intent.ACTION_VIEW, SiteLinks.WEBSITE.toUri())
            .addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.website_no_browser, Toast.LENGTH_LONG).show()
        }
    }

    private companion object {
        // Long enough that it never fires during the fiddly first minutes of a session, short
        // enough to matter over the 45-minute run §29.4 W4 wants to profile.
        const val DIM_AFTER_MS = 3 * 60 * 1000L
        // Not zero: the screen must stay readable across the table, just not blazing.
        const val DIMMED_BRIGHTNESS = 0.08f
        const val BRIGHTNESS_OVERRIDE_NONE = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    }
}
