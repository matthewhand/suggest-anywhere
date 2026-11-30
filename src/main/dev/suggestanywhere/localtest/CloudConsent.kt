package dev.suggestanywhere.localtest

import android.content.Context
import android.content.SharedPreferences

internal class CloudConsent(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("screen_cloud_consent", Context.MODE_PRIVATE))
    fun enabled() = prefs.getBoolean("allowed", false)
    fun permit(allow: Boolean) = prefs.edit().putBoolean("allowed", allow).commit()
}
