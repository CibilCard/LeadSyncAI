package com.leadsync.ai.engine

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.leadsync.ai.data.LeadEntity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ExcelCsvExporter {

    fun exportAndShare(context: Context, leads: List<LeadEntity>) {
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("ddMMMyy_HHmm", Locale.US).format(Date())
        val outFile = File(exportDir, "LeadSyncAI_Updated_Report_$stamp.csv")

        val sb = StringBuilder()
        sb.append("\uFEFF")
        sb.appendLine(
            listOf(
                "LeadId",
                "Contact Name",
                "Customer Name",
                "Mobile (+91)",
                "Product Name",
                "FD Stage Bucket",
                "Lead Status",
                "Lead Sub Status",
                "Days Left",
                "Remark",
                "AI Lead Sentiment",
                "Follow-Up Required",
                "Follow-Up Date",
                "AI Call Summary",
                "Next Action",
                "Recording File"
            ).joinToString(",") { escapeCsv(it) }
        )

        for (l in leads) {
            sb.appendLine(
                listOf(
                    l.leadId,
                    l.formattedContactName,
                    l.customerName,
                    l.mobileWithCode,
                    l.productName,
                    l.leadBucket,
                    l.csvLeadStatus,
                    l.csvSubStatus,
                    l.daysLeftToExpiry.toString(),
                    l.csvRemark,
                    l.aiSentiment,
                    if (l.followUpRequired) "YES" else "NO",
                    l.followUpDate,
                    l.callSummary,
                    l.nextAction,
                    l.lastCallFileName
                ).joinToString(",") { escapeCsv(it) }
            )
        }

        outFile.writeText(sb.toString(), Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            outFile
        )

        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "LeadSync AI Updated Report ($stamp)")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share / Save Updated Excel CSV"))
    }

    private fun escapeCsv(value: String): String {
        val clean = value.replace("\r", " ").replace("\n", " ")
        return "\"${clean.replace("\"", "\"\"")}\""
    }
}
