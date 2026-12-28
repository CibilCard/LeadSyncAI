package com.leadsync.ai.engine

import android.accounts.AccountManager
import android.content.ContentProviderOperation
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import com.leadsync.ai.data.LeadEntity

object GoogleContactsSync {

    data class SyncSummary(
        val addedCount: Int,
        val alreadyExistsCount: Int,
        val failedCount: Int
    )

    fun syncLeadsToGoogleContacts(
        context: Context,
        leads: List<LeadEntity>,
        onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): SyncSummary {
        val googleAccount = findPrimaryGoogleAccount(context)
        var added = 0
        var existed = 0
        var failed = 0

        leads.forEachIndexed { index, lead ->
            try {
                if (contactExists(context, lead.mobileWithCode) || contactExists(context, lead.phoneKey)) {
                    existed++
                } else {
                    insertContact(
                        context = context,
                        displayName = lead.formattedContactName,
                        phoneNumber = lead.mobileWithCode,
                        note = buildString {
                            if (lead.leadId.isNotBlank()) append("LeadId: ${lead.leadId} | ")
                            if (lead.productName.isNotBlank()) append("${lead.productName} | ")
                            if (lead.csvLeadStatus.isNotBlank()) append(lead.csvLeadStatus)
                        }.trim(),
                        accountName = googleAccount?.first,
                        accountType = googleAccount?.second
                    )
                    added++
                }
            } catch (_: Exception) {
                failed++
            }
            onProgress(index + 1, leads.size)
        }

        return SyncSummary(added, existed, failed)
    }

    private fun findPrimaryGoogleAccount(context: Context): Pair<String, String>? {
        return try {
            val accounts = AccountManager.get(context).getAccountsByType("com.google")
            accounts.firstOrNull()?.let { it.name to it.type }
        } catch (_: Exception) {
            null
        }
    }

    private fun contactExists(context: Context, phone: String): Boolean {
        val uri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(phone)
        )
        context.contentResolver.query(
            uri,
            arrayOf(ContactsContract.PhoneLookup._ID),
            null,
            null,
            null
        )?.use { cursor ->
            return cursor.moveToFirst()
        }
        return false
    }

    private fun insertContact(
        context: Context,
        displayName: String,
        phoneNumber: String,
        note: String,
        accountName: String?,
        accountType: String?
    ) {
        val ops = ArrayList<ContentProviderOperation>()

        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, accountType)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, accountName)
                .build()
        )

        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(
                    ContactsContract.Data.MIMETYPE,
                    ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE
                )
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, displayName)
                .build()
        )

        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(
                    ContactsContract.Data.MIMETYPE,
                    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE
                )
                .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phoneNumber)
                .withValue(
                    ContactsContract.CommonDataKinds.Phone.TYPE,
                    ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                )
                .build()
        )

        if (note.isNotBlank()) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE
                    )
                    .withValue(ContactsContract.CommonDataKinds.Note.NOTE, note)
                    .build()
            )
        }

        context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
    }
}
