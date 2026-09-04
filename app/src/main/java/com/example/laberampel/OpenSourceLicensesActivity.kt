package com.example.laberampel

import android.os.Bundle
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.MaterialToolbar

/**
 * Third-party license notices, shipped inside the app itself rather than only living in the
 * source repository's docs -- several of the bundled components' licenses (Apache-2.0 in
 * particular) expect their attribution notices to travel with distributed copies of the software,
 * not just be discoverable in source control. Content lives in
 * `app/src/main/assets/open_source_notices.txt`, not hardcoded here, so it can be edited without
 * touching code -- see that file for what's listed and why (and what's deliberately not listed:
 * research-only/test-only dependencies like the AMI Corpus test fixture or Paparazzi never ship
 * in this app's own APK, so they don't belong on a notices screen for people running it).
 */
class OpenSourceLicensesActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_open_source_licenses)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        // setSupportActionBar() overrides the toolbar's own XML android:title with the
        // Activity/app label otherwise (silently shows "Laberampel" instead of this screen's own
        // title) -- set it explicitly after, same fix MainActivity doesn't need only because it
        // doesn't override the app's own default label.
        supportActionBar?.title = getString(R.string.open_source_licenses)
        toolbar.setNavigationOnClickListener { finish() }

        // Same as MainActivity -- targetSdk 36 forces edge-to-edge, so without this the toolbar
        // draws underneath (not below) the status bar instead of just behind a transparent one.
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        val noticesText = assets.open(NOTICES_ASSET).bufferedReader().use { it.readText() }
        findViewById<TextView>(R.id.tvNotices).text = noticesText
    }

    private companion object {
        const val NOTICES_ASSET = "open_source_notices.txt"
    }
}
