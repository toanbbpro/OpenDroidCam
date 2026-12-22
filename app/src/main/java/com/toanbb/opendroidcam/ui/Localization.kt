package com.toanbb.opendroidcam.ui

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import com.toanbb.opendroidcam.model.AppLanguage
import java.util.Locale

val LocalAppStringsContext = staticCompositionLocalOf<Context> {
    error("LocalAppStringsContext not provided")
}

fun Context.localizedContext(language: AppLanguage): Context {
    if (language == AppLanguage.SYSTEM) return this
    val locale = when (language) {
        AppLanguage.EN -> Locale.ENGLISH
        AppLanguage.VI -> Locale("vi")
        AppLanguage.SYSTEM -> return this
    }
    val config = Configuration(resources.configuration).apply {
        setLocale(locale)
    }
    return createConfigurationContext(config)
}

@Composable
fun tr(@StringRes id: Int, vararg args: Any): String {
    val ctx = LocalAppStringsContext.current
    return if (args.isEmpty()) ctx.getString(id) else ctx.getString(id, *args)
}
