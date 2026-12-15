package com.potflix.presentation.theme

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

enum class PousheThemeMode(val label: String) {
    WHITE("White"),
    DARK("Dark"),
    AMOLED("AMOLED")
}

object PousheThemeController {
    private const val PREFS = "poushe_appearance"
    private const val KEY_MODE = "theme_mode"

    var mode by mutableStateOf(PousheThemeMode.AMOLED)
        private set

    fun initialize(context: Context) {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MODE, PousheThemeMode.AMOLED.name)
        mode = runCatching { PousheThemeMode.valueOf(saved ?: PousheThemeMode.AMOLED.name) }
            .getOrDefault(PousheThemeMode.AMOLED)
    }

    fun setMode(context: Context, newMode: PousheThemeMode) {
        mode = newMode
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODE, newMode.name)
            .apply()
    }
}

object PousheGlassPalette {
    fun headerGradient(mode: PousheThemeMode): List<Color> = when (mode) {
        PousheThemeMode.WHITE -> listOf(Color(0xDDFBFCFF), Color(0xA6F5F3FF), Color.Transparent)
        PousheThemeMode.DARK -> listOf(Color(0x66414E70), Color(0x333C4968), Color.Transparent)
        PousheThemeMode.AMOLED -> listOf(Color.Black, Color.Black, Color.Transparent)
    }

    fun headerContent(mode: PousheThemeMode): Color =
        if (mode == PousheThemeMode.WHITE) Color(0xFF171827) else Color.White

    fun navigationSurface(mode: PousheThemeMode): Color = when (mode) {
        PousheThemeMode.WHITE -> Color(0xDDFBFCFF)
        PousheThemeMode.DARK -> Color(0x4D303B55)
        PousheThemeMode.AMOLED -> Color.Black
    }

    fun navigationBorder(mode: PousheThemeMode): Color = when (mode) {
        PousheThemeMode.WHITE -> Color(0x665B527D)
        PousheThemeMode.DARK -> Color(0x99D9DFFF)
        PousheThemeMode.AMOLED -> Color(0xCCFFFFFF)
    }

    fun settingsSurface(mode: PousheThemeMode): Color = when (mode) {
        PousheThemeMode.WHITE -> Color(0xDDFBFCFF)
        PousheThemeMode.DARK -> Color(0x66303B55)
        PousheThemeMode.AMOLED -> Color.Black
    }
}
