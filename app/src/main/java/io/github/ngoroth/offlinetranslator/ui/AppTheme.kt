package io.github.ngoroth.offlinetranslator.ui

import android.content.Context
import androidx.core.content.edit
import io.github.ngoroth.offlinetranslator.R

/** A display preference, independent of translation settings and running audio sessions. */
enum class AppTheme(val id: String, val label: Int) {
    SYSTEM("system", R.string.theme_system),
    LIGHT("light", R.string.theme_light),
    DARK("dark", R.string.theme_dark);

    fun save(context: Context) {
        preferences(context).edit { putString(KEY, id) }
    }

    companion object {
        private const val KEY = "app_theme"
        private fun preferences(context: Context) = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)

        fun current(context: Context): AppTheme {
            val saved = preferences(context).getString(KEY, null)
            return entries.firstOrNull { it.id == saved } ?: SYSTEM
        }
    }
}
