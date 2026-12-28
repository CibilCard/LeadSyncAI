package com.leadsync.ai.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.leadsync.ai.data.AppPrefs
import com.leadsync.ai.data.LeadEntity

object WhatsAppHelper {

    fun openWhatsAppChat(
        context: Context,
        lead: LeadEntity,
        useWelcomeTemplate: Boolean = false,
        customMessage: String? = null
    ) {
        val prefs = AppPrefs(context)
        val cleanNumber = lead.mobileWithCode.filter { it.isDigit() }
        val template = customMessage ?: if (useWelcomeTemplate) prefs.welcomeWhatsAppMessage else prefs.defaultWhatsAppMessage
        val message = template
            .replace("{name}", lead.customerName)
            .replace("{product}", lead.productName.ifBlank { "ZET FD Credit Card" })
            .replace("{status}", lead.csvLeadStatus)

        val url = "https://wa.me/$cleanNumber?text=${Uri.encode(message)}"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(context, "WhatsApp not found on this phone", Toast.LENGTH_SHORT).show()
        }
    }
}
