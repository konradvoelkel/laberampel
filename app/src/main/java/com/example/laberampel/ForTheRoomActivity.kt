package com.example.laberampel

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

/** Hosts [ForTheRoomScreen] (DEVELOPMENT_PLAN.md §32): the large-type notice for the room. */
class ForTheRoomActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LaberampelTheme {
                ForTheRoomScreen(onBack = { finish() })
            }
        }
    }
}
