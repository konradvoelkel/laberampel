package com.example.laberampel

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

/**
 * Hosts [OpenSourceLicensesScreen]. Content lives in `app/src/main/assets/open_source_notices.txt`,
 * not hardcoded here, so it can be edited without touching code -- see that file for what's
 * listed and why (and what's deliberately not listed: research-only/test-only dependencies like
 * the AMI Corpus test fixture or Paparazzi never ship in this app's own APK, so they don't belong
 * on a notices screen for people running it).
 */
class OpenSourceLicensesActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val noticesText = assets.open(NOTICES_ASSET).bufferedReader().use { it.readText() }
        setContent {
            LaberampelTheme {
                OpenSourceLicensesScreen(notices = noticesText, onBack = { finish() })
            }
        }
    }

    private companion object {
        const val NOTICES_ASSET = "open_source_notices.txt"
    }
}
