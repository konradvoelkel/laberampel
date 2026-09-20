package com.example.laberampel

import android.os.Bundle
import android.webkit.WebView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.MaterialToolbar
import java.util.Locale

/**
 * "Why share and turns?" (DEVELOPMENT_PLAN.md §34.7): the rationale page, static HTML from
 * `assets/rationale/` (`index.html`, `de.html`), shown in a WebView with everything switched off
 * that a WebView can switch off. The page is written under `docs/rationale/` and copied in by
 * `app/scripts/copy_rationale.sh`; until that page exists the asset is a placeholder.
 *
 * Privacy posture: JavaScript off, network loads blocked, file-system and content-provider access
 * off. `blockNetworkLoads = true` needs no permission -- it is setting it to *false* that requires
 * INTERNET, which this app does not have (§31.4); `file:///android_asset/` is served from the APK
 * regardless of `allowFileAccess`.
 */
class RationaleActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_rationale)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.title = getString(R.string.rationale_title)
        toolbar.setNavigationOnClickListener { finish() }

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        val webView = findViewById<WebView>(R.id.webRationale)
        webView.settings.apply {
            javaScriptEnabled = false
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            domStorageEnabled = false
            databaseEnabled = false
        }
        webView.loadUrl("file:///android_asset/" + assetFor(Locale.getDefault()))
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
