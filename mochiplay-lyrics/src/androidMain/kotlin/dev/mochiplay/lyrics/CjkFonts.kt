package dev.mochiplay.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

// Android's font collection already selects regional faces using Paint.textLocales.
@Composable
internal actual fun platformCjkFamily(language: String, weight: FontWeight): FontFamily? = null
