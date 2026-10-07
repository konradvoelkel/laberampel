package com.example.laberampel

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import java.util.Locale

/**
 * Hosts [RationaleScreen] (DEVELOPMENT_PLAN.md §34.7): the rationale page from `assets/rationale/`
 * (`index.html`, `de.html`), written under `docs/rationale/` and copied in by
 * `app/scripts/copy_rationale.sh`.
 */
class RationaleActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val asset = assetFor(Locale.getDefault())
        setContent {
            LaberampelTheme {
                RationaleScreen(assetPath = asset, onBack = { finish() })
            }
        }
    }

    /** German readers get `de.html` when the build has it; everyone else the English page. */
    private fun assetFor(locale: Locale): String {
        val german = "$ASSET_DIR/de.html"
        val hasGerman = runCatching { assets.list(ASSET_DIR)?.contains("de.html") == true }.getOrDefault(false)
        return if (locale.language == "de" && hasGerman) german else "$ASSET_DIR/index.html"
    }

    private companion object {
        const val ASSET_DIR = "rationale"
    }
}
