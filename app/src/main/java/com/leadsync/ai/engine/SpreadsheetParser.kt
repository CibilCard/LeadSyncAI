package com.leadsync.ai.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.leadsync.ai.data.LeadBucket
import com.leadsync.ai.data.LeadEntity
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream

object SpreadsheetParser {

    data class ParseResult(
        val leads: List<LeadEntity>,
        val skippedRows: Int
    )

    private val dateFormats = listOf(
        SimpleDateFormat("dd/MM/yyyy hh.mm.ss a", Locale.US),
        SimpleDateFormat("dd/MM/yyyy hh:mm:ss a", Locale.US),
        SimpleDateFormat("dd-MM-yyyy hh:mm:ss a", Locale.US),
        SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.US),
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US),
        SimpleDateFormat("dd/MM/yyyy", Locale.US)
    )

    fun parseUri(
        context: Context,
        uri: Uri,
        prefix: String,
        countryCode: String
    ): ParseResult {
        val fileName = getDisplayName(context, uri).lowercase()
        val inputStream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Cannot open selected file.")

        val rows: List<List<String>> = inputStream.use { stream ->
            if (fileName.endsWith(".xlsx")) parseXlsxRows(stream) else parseCsvRows(stream)
        }

        if (rows.isEmpty()) return ParseResult(emptyList(), 0)

        val headers = rows.first().map { it.trim().lowercase().replace("\uFEFF", "") }
        val idxLeadId = findColumn(headers, listOf("leadid", "lead id", "id"))
        val idxStartDate = findColumn(headers, listOf("lead start date", "start date", "date"))
        val idxName = findColumn(headers, listOf("customer name", "name", "lead name", "client name"))
        val idxPhone = findColumn(headers, listOf("customer mobile number", "mobile", "phone", "mobile number", "phone number"))
        val idxProduct = findColumn(headers, listOf("product name", "product"))
        val idxStatus = findColumn(headers, listOf("lead status", "status"))
        val idxSubStatus = findColumn(headers, listOf("lead sub status", "sub status"))
        val idxRemark = findColumn(headers, listOf("remark", "remarks", "notes"))
        val idxPayout = findColumn(headers, listOf("lead payout", "payout"))
        val idxDaysLeft = findColumn(headers, listOf("days left to lead expiry", "days left"))
        val idxLastUpdate = findColumn(headers, listOf("lead last update date", "last update"))
        val idxAging = findColumn(headers, listOf("aging"))
        val idxAdvisor = findColumn(headers, listOf("advisor name", "advisor"))

        val batchDateLabel = SimpleDateFormat("dd MMM yyyy", Locale.US).format(Date())
        val mapByPhone = LinkedHashMap<String, LeadEntity>()
        var skipped = 0

        for (i in 1 until rows.size) {
            val row = rows[i]
            val rawPhone = row.getOrNull(idxPhone)?.trim().orEmpty()
            val phoneKey = normalizeLast10Digits(rawPhone)
            if (phoneKey.length != 10) {
                skipped++
                continue
            }

            val rawName = row.getOrNull(idxName)?.trim()
                ?.replace(Regex("\\s+"), " ")
                .orEmpty()
                .ifEmpty { "Lead $phoneKey" }

            val formattedName = if (rawName.startsWith(prefix.trim(), ignoreCase = true) && prefix.isNotBlank()) {
                rawName
            } else {
                "$prefix$rawName".trim()
            }

            val cleanCode = if (countryCode.startsWith("+")) countryCode else "+$countryCode"
            val mobileWithCode = "$cleanCode$phoneKey"

            val status = row.getOrNull(idxStatus)?.trim().orEmpty()
            val subStatus = row.getOrNull(idxSubStatus)?.trim().orEmpty()
            val remark = row.getOrNull(idxRemark)?.trim().orEmpty()
            val startDateStr = row.getOrNull(idxStartDate)?.trim().orEmpty()
            val startEpoch = parseDateMillis(startDateStr)
            val daysLeft = row.getOrNull(idxDaysLeft)?.trim()?.toIntOrNull() ?: 0

            val bucket = classifyBucket(status, subStatus, remark)

            mapByPhone[phoneKey] = LeadEntity(
                phoneKey = phoneKey,
                leadId = row.getOrNull(idxLeadId)?.trim().orEmpty(),
                customerName = rawName,
                formattedContactName = formattedName,
                mobileWithCode = mobileWithCode,
                productName = row.getOrNull(idxProduct)?.trim().orEmpty(),
                csvLeadStatus = status,
                csvSubStatus = subStatus,
                csvRemark = remark,
                leadBucket = bucket,
                leadPayout = row.getOrNull(idxPayout)?.trim().orEmpty().ifEmpty { "0.0" },
                leadStartDate = startDateStr,
                leadStartEpochMillis = startEpoch,
                leadLastUpdateDate = row.getOrNull(idxLastUpdate)?.trim().orEmpty(),
                daysLeftToExpiry = daysLeft,
                aging = row.getOrNull(idxAging)?.trim().orEmpty(),
                advisorName = row.getOrNull(idxAdvisor)?.trim().orEmpty(),
                welcomePending = true,
                importedBatchDate = batchDateLabel
            )
        }

        return ParseResult(mapByPhone.values.toList(), skipped)
    }

    // Strict separation per user's business logic:
    // 1. SALE_COMPLETED = Sale Completed / Card Approved (ONLY final approved/completed sales!)
    // 2. FD_CREATED     = FD payment is successful (Activation / next step still pending)
    // 3. FD_PENDING     = Application In-Progress / FD Payment Failed / Refunded / KYC / Aadhaar / Bank pending
    // 4. LINK_SHARED    = Fresh Link Shared
    // 5. REJECTED       = Rejected / Declined / Cancelled
    // 6. EXPIRED        = Lead Expired
    fun classifyBucket(status: String, subStatus: String, remark: String): String {
        val combined = "$status | $subStatus | $remark".lowercase()
        return when {
            combined.contains("reject") || combined.contains("declin") || combined.contains("cancel") ->
                LeadBucket.REJECTED
            combined.contains("expired") || status.equals("Lead Expired", ignoreCase = true) ->
                LeadBucket.EXPIRED
            status.equals("Sale Completed", ignoreCase = true) ||
                subStatus.equals("Card Approved", ignoreCase = true) ||
                combined.contains("approved for the sbm zet") ->
                LeadBucket.SALE_COMPLETED
            combined.contains("fd payment is successful") ||
                combined.contains("fd created") ->
                LeadBucket.FD_CREATED
            status.equals("Application In-Progress", ignoreCase = true) ||
                combined.contains("fd payment has failed") ||
                combined.contains("fd payment failed") ||
                combined.contains("refunded") ||
                combined.contains("kyc") ||
                combined.contains("aadhaar") ||
                combined.contains("bank account") ->
                LeadBucket.FD_PENDING
            else -> LeadBucket.LINK_SHARED
        }
    }

    private fun parseDateMillis(raw: String): Long {
        if (raw.isBlank()) return 0L
        for (fmt in dateFormats) {
            try {
                val d = fmt.parse(raw)
                if (d != null) return d.time
            } catch (_: Exception) {
            }
        }
        return 0L
    }

    fun normalizeLast10Digits(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return if (digits.length >= 10) digits.takeLast(10) else digits
    }

    private fun findColumn(headers: List<String>, candidates: List<String>): Int {
        for (c in candidates) {
            val exact = headers.indexOfFirst { it == c }
            if (exact >= 0) return exact
        }
        for (c in candidates) {
            val partial = headers.indexOfFirst { it.contains(c) }
            if (partial >= 0) return partial
        }
        return -1
    }

    private fun parseCsvRows(input: InputStream): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
        var line: String?
        while (reader.readLine().also { line = it } != null) {
            val l = line ?: continue
            if (l.isBlank()) continue
            rows.add(parseCsvLine(l))
        }
        return rows
    }

    private fun parseCsvLine(line: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        current.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == ',' && !inQuotes -> {
                    result.add(current.toString())
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
            i++
        }
        result.add(current.toString())
        return result
    }

    private fun parseXlsxRows(input: InputStream): List<List<String>> {
        var sharedStringsXml: ByteArray? = null
        var sheetXml: ByteArray? = null

        ZipInputStream(input).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                when (entry.name) {
                    "xl/sharedStrings.xml" -> sharedStringsXml = zis.readBytes()
                    "xl/worksheets/sheet1.xml" -> sheetXml = zis.readBytes()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val sharedStrings = mutableListOf<String>()
        sharedStringsXml?.let { bytes ->
            val parser = XmlPullParserFactory.newInstance().newPullParser()
            parser.setInput(bytes.inputStream(), "UTF-8")
            var event = parser.eventType
            var insideSi = false
            val sb = StringBuilder()
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        if (parser.name == "si") {
                            insideSi = true
                            sb.setLength(0)
                        } else if (insideSi && parser.name == "t") {
                            sb.append(parser.nextText())
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "si") {
                            sharedStrings.add(sb.toString())
                            insideSi = false
                        }
                    }
                }
                event = parser.next()
            }
        }

        val rows = mutableListOf<List<String>>()
        sheetXml?.let { bytes ->
            val parser = XmlPullParserFactory.newInstance().newPullParser()
            parser.setInput(bytes.inputStream(), "UTF-8")
            var event = parser.eventType
            var currentRow = mutableListOf<String>()
            var cellType = ""
            var cellRef = ""
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        when (parser.name) {
                            "row" -> currentRow = mutableListOf()
                            "c" -> {
                                cellType = parser.getAttributeValue(null, "t") ?: ""
                                cellRef = parser.getAttributeValue(null, "r") ?: ""
                            }
                            "v", "t" -> {
                                val rawVal = parser.nextText()
                                val value = if (cellType == "s") {
                                    rawVal.toIntOrNull()?.let { sharedStrings.getOrNull(it) } ?: rawVal
                                } else {
                                    rawVal
                                }
                                val colIdx = columnIndexFromRef(cellRef)
                                while (currentRow.size < colIdx) currentRow.add("")
                                if (colIdx == currentRow.size) currentRow.add(value)
                                else currentRow[colIdx] = value
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "row" && currentRow.any { it.isNotBlank() }) {
                            rows.add(currentRow)
                        }
                    }
                }
                event = parser.next()
            }
        }
        return rows
    }

    private fun columnIndexFromRef(ref: String): Int {
        val letters = ref.takeWhile { it.isLetter() }.uppercase()
        var idx = 0
        for (c in letters) {
            idx = idx * 26 + (c - 'A' + 1)
        }
        return (idx - 1).coerceAtLeast(0)
    }

    private fun getDisplayName(context: Context, uri: Uri): String {
        var name = ""
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && nameIndex >= 0) {
                name = cursor.getString(nameIndex) ?: ""
            }
        }
        return name
    }
}
