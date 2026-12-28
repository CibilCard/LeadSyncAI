package com.leadsync.ai.data

import android.content.Context

class AppPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("leadsync_prefs", Context.MODE_PRIVATE)

    var geminiApiKey: String
        get() = prefs.getString("gemini_api_key", "") ?: ""
        set(value) = prefs.edit().putString("gemini_api_key", value.trim()).apply()

    var geminiModel: String
        get() = prefs.getString("gemini_model", "gemini-3.5-flash-lite") ?: "gemini-3.5-lite"
        set(value) = prefs.edit().putString("gemini_model", value.trim()).apply()

    var contactPrefix: String
        get() = prefs.getString("contact_prefix", "Z ") ?: "Z "
        set(value) = prefs.edit().putString("contact_prefix", value).apply()

    var countryCode: String
        get() = prefs.getString("country_code", "+91") ?: "+91"
        set(value) = prefs.edit().putString("country_code", value.trim()).apply()

    var recordingFolderUri: String
        get() = prefs.getString("recording_folder_uri", "") ?: ""
        set(value) = prefs.edit().putString("recording_folder_uri", value).apply()

    var defaultWhatsAppMessage: String
        get() = prefs.getString(
            "default_wa_msg",
            "नमस्ते {name} जी, आपके {product} आवेदन के संबंध में बात हुई थी। आगे की जानकारी और लिंक के लिए कृपया रिप्लाई करें।"
        ) ?: ""
        set(value) = prefs.edit().putString("default_wa_msg", value).apply()

    var autoSyncEnabled: Boolean
        get() = prefs.getBoolean("auto_sync_enabled", true)
        set(value) = prefs.edit().putBoolean("auto_sync_enabled", value).apply()
}
