package com.urp.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val sysDark = isSystemInDarkTheme()
            val dark = vm.darkMode ?: sysDark
            UrpTheme(dark) {
                // واجهة عربية بالكامل: نفرض RTL
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    UrpApp(vm, dark)
                }
            }
        }
    }
}

@Composable
fun UrpTheme(dark: Boolean, content: @Composable () -> Unit) {
    val scheme = if (dark) darkColorScheme(
        primary = Color(0xFF2DD4BF), onPrimary = Color(0xFF00201C),
        secondary = Color(0xFF93C5FD), background = Color(0xFF0B1215),
        surface = Color(0xFF121C20), surfaceVariant = Color(0xFF1B2A30),
    ) else lightColorScheme(
        primary = Color(0xFF0F766E), secondary = Color(0xFF1D4ED8),
        background = Color(0xFFF4F8F8), surface = Color.White, surfaceVariant = Color(0xFFE3EEEE),
    )
    MaterialTheme(colorScheme = scheme, content = content)
}
