package com.leadsync.ai.data

import android.content.Context

class AppPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("leadsync_prefs_v3", Context.MODE_PRIVATE)

    var geminiApiKey: String
        get() = prefs.getString("gemini_api_key", "") ?: ""
        set(value) = prefs.edit().putString("gemini_api_key", value.trim()).apply()

    var geminiModel: String
        get() {
            val saved = prefs.getString("gemini_model", "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite"
            // Never allow deprecated 2.5-flash for new keys
            return if (saved.isBlank() || saved.contains("2.5-flash")) "gemini-3.5-flash-lite" else saved
        }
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

    var welcomeWhatsAppMessage: String
        get() = prefs.getString(
            "welcome_wa_msg",
            "नमस्ते {name} जी! आपके {product} के आवेदन के लिए धन्यवाद। मैं आपका क्रेडिट कार्ड एडवाइज़र हूँ — अगर आपको FD या KYC स्टेप्स में कोई मदद चाहिए तो कृपया यहाँ मैसेज करें।"
        ) ?: ""
        set(value) = prefs.edit().putString("welcome_wa_msg", value).apply()

    var defaultWhatsAppMessage: String
        get() = prefs.getString(
            "default_wa_msg",
            "नमस्ते {name} जी, आपके {product} के संबंध में हमारी बात हुई थी। आगे की जानकारी और सहायता के लिए कृपया रिप्लाई करें।"
        ) ?: ""
        set(value) = prefs.edit().putString("default_wa_msg", value).apply()

    var autoSyncEnabled: Boolean
        get() = prefs.getBoolean("auto_sync_enabled", true)
        set(value) = prefs.edit().putBoolean("auto_sync_enabled", value).apply()
}
