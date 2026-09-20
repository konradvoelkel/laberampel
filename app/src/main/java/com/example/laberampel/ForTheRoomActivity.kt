package com.example.laberampel

import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.MaterialToolbar

/**
 * The screen to hold up before a session (DEVELOPMENT_PLAN.md §32): what the phone is doing and
 * what it is not, in large type, addressed to the people in the room who did not install the app.
 * Pure static text from `activity_for_the_room.xml`; the words live in `strings.xml` (and
 * `values-de`) so they can be changed without touching code. Nothing here is interactive on
 * purpose -- this is a notice, not a consent form.
 */
class ForTheRoomActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_for_the_room)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        // Same as OpenSourceLicensesActivity: setSupportActionBar() replaces the XML title with the
        // app label unless it is set again afterwards.
        supportActionBar?.title = getString(R.string.for_the_room_title)
        toolbar.setNavigationOnClickListener { finish() }

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
    }
}
