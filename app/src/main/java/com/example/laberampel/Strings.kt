package com.example.laberampel

import android.content.Context
import androidx.annotation.ColorRes
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat

/**
 * Resources the ViewModel needs by id (DEVELOPMENT_PLAN.md §49): display names, status lines and
 * the speaker palette's colours. An interface so the ViewModel is a plain JVM subject in tests,
 * where [Strings] is a fake that echoes the id; on the device it is [AndroidStrings].
 */
interface Strings {
    fun get(@StringRes id: Int, vararg args: Any): String
    fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String
    fun color(@ColorRes id: Int): Int
}

class AndroidStrings(private val context: Context) : Strings {
    override fun get(@StringRes id: Int, vararg args: Any): String = context.getString(id, *args)
    override fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String = context.resources.getQuantityString(id, count, *args)
    override fun color(@ColorRes id: Int): Int = ContextCompat.getColor(context, id)
}
