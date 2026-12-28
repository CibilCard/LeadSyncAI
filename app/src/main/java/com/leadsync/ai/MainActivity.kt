package com.leadsync.ai

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leadsync.ai.data.AppDatabase
import com.leadsync.ai.data.AppPrefs
import com.leadsync.ai.data.LeadBucket
import com.leadsync.ai.data.LeadEntity
import com.leadsync.ai.engine.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private var sharedAudioUriState = mutableStateOf<Uri?>(null)
    private var requestedTabState = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)
        NotificationHelper.ensureChannel(this)

        val prefs = AppPrefs(this)
        if (prefs.autoSyncEnabled) {
            RecordingSyncWorker.schedule(this)
            DailyFollowUpDigestWorker.schedule(this)
        }

        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    primary = Color(0xFF1A56DB),
                    secondary = Color(0xFF0E9F6E),
                    background = Color(0xFFF6F8FB)
                )
            ) {
                LeadSyncApp(
                    initialTab = requestedTabState.intValue,
                    sharedAudioUri = sharedAudioUriState.value,
                    onClearSharedAudio = { sharedAudioUriState.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val openTab = intent?.getIntExtra("open_tab", -1) ?: -1
        if (openTab in 0..3) {
            requestedTabState.intValue = openTab
        }
        if (intent?.action == Intent.ACTION_SEND && intent.type?.startsWith("audio/") == true) {
            val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            sharedAudioUriState.value = uri
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LeadSyncApp(
    initialTab: Int,
    sharedAudioUri: Uri?,
    onClearSharedAudio: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { AppDatabase.getInstance(context) }
    val dao = remember { db.leadDao() }
    val prefs = remember { AppPrefs(context) }

    val leads by dao.observeAllLeads().collectAsState(initial = emptyList())
    var selectedTab by remember { mutableIntStateOf(initialTab) }
    var activeLeadForSheet by remember { mutableStateOf<LeadEntity?>(null) }
    var statusBanner by remember { mutableStateOf("") }
    var isBusy by remember { mutableStateOf(false) }

    LaunchedEffect(initialTab) { selectedTab = initialTab }

    val followUpAndPositiveCount = remember(leads) {
        leads.count { it.followUpRequired || it.aiSentiment == "POSITIVE" || it.aiSentiment == "CALLBACK" }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    LaunchedEffect(Unit) {
        val perms = mutableListOf(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.WRITE_CONTACTS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.READ_MEDIA_AUDIO)
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    // Handle 1-tap shared audio recording if sent from Dialer
    LaunchedEffect(sharedAudioUri) {
        if (sharedAudioUri != null) {
            selectedTab = 2
            isBusy = true
            statusBanner = "Shared recording received. Matching lead & analyzing..."
            withContext(Dispatchers.IO) {
                try {
                    val all = dao.getAllLeads()
                    val byPhone = all.associateBy { it.phoneKey }
                    val name = sharedAudioUri.lastPathSegment.orEmpty()
                    val matched = XiaomiRecordingScanner.matchLeadFromFilename(name, byPhone, all, prefs.contactPrefix)
                    if (matched != null) {
                        val res = GeminiAudioAnalyzer.analyzeRecording(
                            context, sharedAudioUri, name, matched.customerName,
                            matched.productName, prefs.geminiApiKey, prefs.geminiModel
                        )
                        dao.updateCallAnalysis(
                            matched.phoneKey, res.sentiment.uppercase(), res.followUpRequired,
                            res.followUpDate, res.summary, res.nextAction, name, System.currentTimeMillis()
                        )
                        statusBanner = "Updated ${matched.customerName}: ${res.sentiment}"
                    } else {
                        statusBanner = "Could not match shared recording ($name) to any lead."
                    }
                } catch (e: Exception) {
                    statusBanner = "Error: ${e.message}"
                }
            }
            isBusy = false
            onClearSharedAudio()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("LeadSync AI", fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = Color.White
                )
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.People, contentDescription = null) },
                    label = { Text("Leads (${leads.size})", maxLines = 1) }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (followUpAndPositiveCount > 0) {
                                    Badge { Text("$followUpAndPositiveCount") }
                                }
                            }
                        ) {
                            Icon(Icons.Default.NotificationsActive, contentDescription = null)
                        }
                    },
                    label = { Text("Follow-Up", maxLines = 1) }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Sync, contentDescription = null) },
                    label = { Text("Sync & AI", maxLines = 1) }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("Settings", maxLines = 1) }
                )
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize().background(Color(0xFFF6F8FB))) {
            when (selectedTab) {
                0 -> LeadsPriorityScreen(
                    leads = leads,
                    onSelectLead = { activeLeadForSheet = it }
                )
                1 -> FollowUpPositiveScreen(
                    leads = leads,
                    onSelectLead = { activeLeadForSheet = it },
                    onMarkDone = { lead ->
                        scope.launch(Dispatchers.IO) {
                            dao.updateFollowUpReminder(lead.phoneKey, false, "", 0L)
                        }
                        Toast.makeText(context, "Follow-up cleared for ${lead.customerName}", Toast.LENGTH_SHORT).show()
                    }
                )
                2 -> SyncControlScreen(
                    leads = leads,
                    isBusy = isBusy,
                    statusBanner = statusBanner,
                    onImportSpreadsheet = { uri ->
                        scope.launch {
                            isBusy = true
                            statusBanner = "Reading Excel/CSV..."
                            withContext(Dispatchers.IO) {
                                try {
                                    val parsed = SpreadsheetParser.parseUri(
                                        context, uri, prefs.contactPrefix, prefs.countryCode
                                    )
                                    var newCount = 0
                                    var updatedCount = 0
                                    val toUpsert = parsed.leads.map { incoming ->
                                        val existing = dao.getLeadByPhone(incoming.phoneKey)
                                        if (existing == null) {
                                            newCount++
                                            incoming
                                        } else {
                                            updatedCount++
                                            existing.copy(
                                                leadId = incoming.leadId.ifBlank { existing.leadId },
                                                csvLeadStatus = incoming.csvLeadStatus,
                                                csvSubStatus = incoming.csvSubStatus,
                                                csvRemark = incoming.csvRemark,
                                                leadBucket = incoming.leadBucket,
                                                leadPayout = incoming.leadPayout,
                                                leadLastUpdateDate = incoming.leadLastUpdateDate,
                                                daysLeftToExpiry = incoming.daysLeftToExpiry,
                                                aging = incoming.aging,
                                                updatedAt = System.currentTimeMillis()
                                            )
                                        }
                                    }
                                    dao.upsertLeads(toUpsert)
                                    statusBanner = "Imported $newCount new leads, updated $updatedCount existing leads (skipped ${parsed.skippedRows})."
                                } catch (e: Exception) {
                                    statusBanner = "Import failed: ${e.message}"
                                }
                            }
                            isBusy = false
                        }
                    },
                    onSyncContacts = {
                        scope.launch {
                            isBusy = true
                            statusBanner = "Syncing unsynced leads to Google Contacts..."
                            withContext(Dispatchers.IO) {
                                val unsynced = dao.getUnsyncedLeads()
                                if (unsynced.isEmpty()) {
                                    statusBanner = "All leads are already synced to Google Contacts."
                                } else {
                                    val summary = GoogleContactsSync.syncLeadsToGoogleContacts(context, unsynced) { cur, tot ->
                                        statusBanner = "Syncing contacts: $cur / $tot"
                                    }
                                    unsynced.forEach { dao.markContactSynced(it.phoneKey) }
                                    statusBanner = "Google Contacts Sync Done: ${summary.addedCount} added, ${summary.alreadyExistsCount} already existed, ${summary.failedCount} failed."
                                }
                            }
                            isBusy = false
                        }
                    },
                    onScanRecordings = {
                        scope.launch {
                            isBusy = true
                            statusBanner = "Scanning Xiaomi call_rec folder..."
                            withContext(Dispatchers.IO) {
                                val report = XiaomiRecordingScanner.scanAndAnalyze(context) { msg ->
                                    statusBanner = msg
                                }
                                statusBanner = buildString {
                                    append("Scanned ${report.scannedFiles} files | Matched ${report.matchedNewCalls} new lead calls | Analyzed ${report.analyzedSuccessfully}.")
                                    if (report.errors.isNotEmpty()) {
                                        append("\nNote: ${report.errors.first()}")
                                    }
                                }
                            }
                            isBusy = false
                        }
                    },
                    onExportCsv = {
                        if (leads.isEmpty()) {
                            Toast.makeText(context, "No leads to export", Toast.LENGTH_SHORT).show()
                        } else {
                            ExcelCsvExporter.exportAndShare(context, leads)
                        }
                    }
                )
                3 -> SettingsScreen(prefs = prefs)
            }
        }
    }

    // Lead Detail & Action Bottom Sheet (Call + WhatsApp + Previous Summary + Reminder Pop-up)
    activeLeadForSheet?.let { lead ->
        val latestLead = leads.find { it.phoneKey == lead.phoneKey } ?: lead
        LeadDetailBottomSheet(
            lead = latestLead,
            onDismiss = { activeLeadForSheet = null },
            onScheduleReminder = { delayMin, label ->
                scope.launch(Dispatchers.IO) {
                    val triggerAt = System.currentTimeMillis() + delayMin * 60_000L
                    dao.updateFollowUpReminder(latestLead.phoneKey, true, label, triggerAt)
                }
                SingleReminderWorker.scheduleAfterMinutes(
                    context = context,
                    phoneKey = latestLead.phoneKey,
                    contactName = latestLead.formattedContactName,
                    summary = latestLead.callSummary.ifBlank { latestLead.csvRemark },
                    delayMinutes = delayMin
                )
                Toast.makeText(context, "Reminder set ($label) for ${latestLead.customerName}", Toast.LENGTH_SHORT).show()
            }
        )
    }
}

@Composable
fun LeadsPriorityScreen(
    leads: List<LeadEntity>,
    onSelectLead: (LeadEntity) -> Unit
) {
    var search by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf("ALL") }

    val fdPendingCount = leads.count { it.leadBucket == LeadBucket.FD_PENDING }
    val linkSharedCount = leads.count { it.leadBucket == LeadBucket.LINK_SHARED }
    val fdDoneCount = leads.count { it.leadBucket == LeadBucket.FD_DONE }
    val rejectedCount = leads.count { it.leadBucket == LeadBucket.REJECTED }
    val expiredCount = leads.count { it.leadBucket == LeadBucket.EXPIRED }
    val expiringSoonCount = leads.count { it.daysLeftToExpiry in 1..5 && it.leadBucket != LeadBucket.FD_DONE }

    val filtered = leads.filter { lead ->
        val matchesSearch = search.isBlank() ||
            lead.customerName.contains(search, ignoreCase = true) ||
            lead.phoneKey.contains(search) ||
            lead.leadId.contains(search) ||
            lead.callSummary.contains(search, ignoreCase = true) ||
            lead.csvRemark.contains(search, ignoreCase = true)

        val matchesFilter = when (selectedFilter) {
            LeadBucket.FD_PENDING -> lead.leadBucket == LeadBucket.FD_PENDING
            LeadBucket.LINK_SHARED -> lead.leadBucket == LeadBucket.LINK_SHARED
            LeadBucket.FD_DONE -> lead.leadBucket == LeadBucket.FD_DONE
            LeadBucket.REJECTED -> lead.leadBucket == LeadBucket.REJECTED
            LeadBucket.EXPIRED -> lead.leadBucket == LeadBucket.EXPIRED
            "EXPIRING_SOON" -> lead.daysLeftToExpiry in 1..5 && lead.leadBucket != LeadBucket.FD_DONE
            else -> true
        }
        matchesSearch && matchesFilter
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        // Priority Summary Cards matching exact CSV stages
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StatPill("FD बाकी", fdPendingCount, Color(0xFFD97706), Modifier.weight(1f)) { selectedFilter = LeadBucket.FD_PENDING }
            StatPill("FD बनी", fdDoneCount, Color(0xFF0E9F6E), Modifier.weight(1f)) { selectedFilter = LeadBucket.FD_DONE }
            StatPill("Link", linkSharedCount, Color(0xFF1A56DB), Modifier.weight(1f)) { selectedFilter = LeadBucket.LINK_SHARED }
            StatPill("Expired", expiredCount, Color(0xFFDC2626), Modifier.weight(1f)) { selectedFilter = LeadBucket.EXPIRED }
        }

        Spacer(Modifier.height(8.dp))

        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = { Text("Search name, mobile, LeadId, remark...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        )

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val chips = listOf(
                "ALL" to "All (${leads.size})",
                LeadBucket.FD_PENDING to "FD बाकी ($fdPendingCount)",
                LeadBucket.LINK_SHARED to "Link Shared ($linkSharedCount)",
                LeadBucket.FD_DONE to "FD बनी ($fdDoneCount)",
                LeadBucket.REJECTED to "Rejected ($rejectedCount)",
                LeadBucket.EXPIRED to "Expired ($expiredCount)",
                "EXPIRING_SOON" to "Expiring ≤5d ($expiringSoonCount)"
            )
            chips.forEach { (key, label) ->
                FilterChip(
                    selected = selectedFilter == key,
                    onClick = { selectedFilter = key },
                    label = { Text(label, fontSize = 12.sp) }
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(filtered, key = { it.phoneKey }) { lead ->
                LeadCardItem(lead = lead, onClick = { onSelectLead(lead) })
            }
        }
    }
}

@Composable
fun FollowUpPositiveScreen(
    leads: List<LeadEntity>,
    onSelectLead: (LeadEntity) -> Unit,
    onMarkDone: (LeadEntity) -> Unit
) {
    val context = LocalContext.current
    var subFilter by remember { mutableStateOf("ALL") }

    val targetLeads = remember(leads, subFilter) {
        leads.filter {
            when (subFilter) {
                "POSITIVE" -> it.aiSentiment == "POSITIVE"
                "FOLLOWUP" -> it.followUpRequired
                "CALLBACK" -> it.aiSentiment == "CALLBACK"
                else -> it.followUpRequired || it.aiSentiment == "POSITIVE" || it.aiSentiment == "CALLBACK"
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Follow-Up & Positive Queue", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            TextButton(
                onClick = {
                    if (targetLeads.isNotEmpty()) {
                        NotificationHelper.showFollowUpPopup(
                            context,
                            7778,
                            "${targetLeads.size} Leads Need Follow-Up",
                            "Top: ${targetLeads.take(3).joinToString(", ") { it.customerName }}"
                        )
                    } else {
                        Toast.makeText(context, "No pending follow-ups right now", Toast.LENGTH_SHORT).show()
                    }
                }
            ) {
                Icon(Icons.Default.Notifications, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Test Pop-Up")
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("ALL" to "All (${targetLeads.size})", "FOLLOWUP" to "Follow-Up", "POSITIVE" to "Positive", "CALLBACK" to "Callback").forEach { (k, lbl) ->
                FilterChip(
                    selected = subFilter == k,
                    onClick = { subFilter = k },
                    label = { Text(lbl, fontSize = 12.sp) }
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        if (targetLeads.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "अभी कोई Positive या Follow-Up लीड नहीं है।\nकॉल रिकॉर्डिंग सिंक करें या किसी लीड पर टैप करके रिमाइंडर सेट करें।",
                    color = Color.Gray,
                    fontSize = 14.sp
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(targetLeads, key = { it.phoneKey }) { lead ->
                    LeadCardItem(
                        lead = lead,
                        onClick = { onSelectLead(lead) },
                        showDoneButton = lead.followUpRequired,
                        onMarkDone = { onMarkDone(lead) }
                    )
                }
            }
        }
    }
}

@Composable
fun LeadCardItem(
    lead: LeadEntity,
    onClick: () -> Unit,
    showDoneButton: Boolean = false,
    onMarkDone: () -> Unit = {}
) {
    val context = LocalContext.current
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(lead.formattedContactName, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${lead.mobileWithCode} • Days Left: ${lead.daysLeftToExpiry}",
                        fontSize = 12.sp,
                        color = Color.Gray
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // 1-Tap WhatsApp Button
                    FilledIconButton(
                        onClick = { WhatsAppHelper.openWhatsAppChat(context, lead) },
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFF25D366))
                    ) {
                        Icon(Icons.Default.Chat, contentDescription = "WhatsApp", tint = Color.White)
                    }
                    // 1-Tap Call Button (ACTION_DIAL)
                    FilledIconButton(
                        onClick = {
                            context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${lead.mobileWithCode}")))
                        }
                    ) {
                        Icon(Icons.Default.Call, contentDescription = "Call")
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                BucketBadge(lead.leadBucket)
                SentimentBadge(lead.aiSentiment)
                if (lead.followUpRequired) {
                    Surface(color = Color(0xFFFEF3C7), shape = RoundedCornerShape(6.dp)) {
                        Text(
                            text = "Follow-Up${if (lead.followUpDate.isNotBlank()) ": ${lead.followUpDate}" else ""}",
                            color = Color(0xFF92400E),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            if (lead.callSummary.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text("पिछली बातचीत: ${lead.callSummary}", fontSize = 13.sp, color = Color(0xFF1F2937), maxLines = 3, overflow = TextOverflow.Ellipsis)
            } else if (lead.csvRemark.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text("Sheet Remark: ${lead.csvRemark}", fontSize = 12.sp, color = Color(0xFF4B5563), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }

            if (showDoneButton) {
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = onMarkDone, contentPadding = PaddingValues(0.dp)) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Mark Follow-Up Done", fontSize = 12.sp)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LeadDetailBottomSheet(
    lead: LeadEntity,
    onDismiss: () -> Unit,
    onScheduleReminder: (delayMinutes: Long, label: String) -> Unit
) {
    val context = LocalContext.current
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(lead.formattedContactName, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text("${lead.mobileWithCode}  |  Lead ID: ${lead.leadId}", fontSize = 13.sp, color = Color.Gray)

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BucketBadge(lead.leadBucket)
                SentimentBadge(lead.aiSentiment)
            }

            // Quick Action Row: Call + WhatsApp
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = {
                        context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${lead.mobileWithCode}")))
                    },
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Icon(Icons.Default.Call, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Call Now")
                }
                Button(
                    onClick = { WhatsAppHelper.openWhatsAppChat(context, lead) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF25D366)),
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Icon(Icons.Default.Chat, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("WhatsApp")
                }
            }

            HorizontalDivider()

            Text("Sheet Details", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text("Product: ${lead.productName}", fontSize = 13.sp)
            Text("Status: ${lead.csvLeadStatus}${if (lead.csvSubStatus.isNotBlank()) " (${lead.csvSubStatus})" else ""}", fontSize = 13.sp)
            Text("Start: ${lead.leadStartDate} | Days Left: ${lead.daysLeftToExpiry} | Payout: ₹${lead.leadPayout}", fontSize = 13.sp)
            if (lead.csvRemark.isNotBlank()) {
                Text("Remark: ${lead.csvRemark}", fontSize = 13.sp, color = Color(0xFF374151))
            }

            HorizontalDivider()

            Text("AI Call Summary (पिछली बातचीत)", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            if (lead.callSummary.isNotBlank()) {
                Text(lead.callSummary, fontSize = 14.sp)
                if (lead.nextAction.isNotBlank()) {
                    Text("Next Step: ${lead.nextAction}", fontSize = 13.sp, color = Color(0xFF1A56DB), fontWeight = FontWeight.SemiBold)
                }
                if (lead.followUpDate.isNotBlank()) {
                    Text("Follow-Up Time: ${lead.followUpDate}", fontSize = 13.sp, color = Color(0xFFB45309))
                }
            } else {
                Text("अभी तक इस लीड की कोई कॉल रिकॉर्डिंग एनालाइज़ नहीं हुई है।", fontSize = 13.sp, color = Color.Gray)
            }

            HorizontalDivider()

            Text("Set Follow-Up Pop-Up Reminder", fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onScheduleReminder(60, "In 1 Hour") }, modifier = Modifier.weight(1f)) {
                    Text("+1 Hr", fontSize = 12.sp)
                }
                OutlinedButton(onClick = { onScheduleReminder(180, "In 3 Hours") }, modifier = Modifier.weight(1f)) {
                    Text("+3 Hr", fontSize = 12.sp)
                }
                OutlinedButton(onClick = { onScheduleReminder(1440, "Tomorrow") }, modifier = Modifier.weight(1f)) {
                    Text("Tomorrow", fontSize = 12.sp)
                }
            }

            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
fun StatPill(label: String, count: Int, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Card(
        modifier = modifier.clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Column(modifier = Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(count.toString(), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = color)
            Text(label, fontSize = 11.sp, color = Color.Gray, maxLines = 1)
        }
    }
}

@Composable
fun BucketBadge(bucket: String) {
    val (label, bg, fg) = when (bucket) {
        LeadBucket.FD_DONE -> Triple("FD Done", Color(0xFFD1FAE5), Color(0xFF065F46))
        LeadBucket.FD_PENDING -> Triple("FD Pending", Color(0xFFFEF3C7), Color(0xFF92400E))
        LeadBucket.REJECTED -> Triple("Rejected", Color(0xFFFEE2E2), Color(0xFF991B1B))
        LeadBucket.EXPIRED -> Triple("Expired", Color(0xFFE5E7EB), Color(0xFF374151))
        else -> Triple("Link Shared", Color(0xFFDBEAFE), Color(0xFF1E40AF))
    }
    Surface(color = bg, shape = RoundedCornerShape(6.dp)) {
        Text(
            label,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun SentimentBadge(sentiment: String) {
    val (bg, fg) = when (sentiment) {
        "POSITIVE" -> Color(0xFFD1FAE5) to Color(0xFF065F46)
        "NEGATIVE" -> Color(0xFFFEE2E2) to Color(0xFF991B1B)
        "CALLBACK" -> Color(0xFFE0E7FF) to Color(0xFF3730A3)
        "NEUTRAL" -> Color(0xFFF3F4F6) to Color(0xFF374151)
        else -> Color(0xFFF3F4F6) to Color(0xFF6B7280)
    }
    Surface(color = bg, shape = RoundedCornerShape(6.dp)) {
        Text(
            sentiment,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun SyncControlScreen(
    leads: List<LeadEntity>,
    isBusy: Boolean,
    statusBanner: String,
    onImportSpreadsheet: (Uri) -> Unit,
    onSyncContacts: () -> Unit,
    onScanRecordings: () -> Unit,
    onExportCsv: () -> Unit
) {
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportSpreadsheet(uri)
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Daily Workflow", fontSize = 20.sp, fontWeight = FontWeight.Bold)

        Button(
            onClick = { filePicker.launch(arrayOf("*/*")) },
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth().height(54.dp)
        ) {
            Icon(Icons.Default.UploadFile, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("1. Upload Daily Excel / CSV File")
        }

        Button(
            onClick = onSyncContacts,
            enabled = !isBusy && leads.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().height(54.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E9F6E))
        ) {
            Icon(Icons.Default.Contacts, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("2. Sync New Leads to Google Contacts (Z + +91)")
        }

        Button(
            onClick = onScanRecordings,
            enabled = !isBusy && leads.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().height(54.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C3AED))
        ) {
            Icon(Icons.Default.GraphicEq, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("3. Scan Xiaomi Recordings & Analyze with Gemini")
        }

        OutlinedButton(
            onClick = onExportCsv,
            enabled = !isBusy && leads.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().height(54.dp)
        ) {
            Icon(Icons.Default.Download, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("4. Export Updated Excel Report (CSV)")
        }

        if (isBusy) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        if (statusBanner.isNotBlank()) {
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                Text(statusBanner, modifier = Modifier.padding(14.dp), fontSize = 14.sp)
            }
        }
    }
}

@Composable
fun SettingsScreen(prefs: AppPrefs) {
    val context = LocalContext.current
    var apiKey by remember { mutableStateOf(prefs.geminiApiKey) }
    var prefix by remember { mutableStateOf(prefs.contactPrefix) }
    var countryCode by remember { mutableStateOf(prefs.countryCode) }
    var waTemplate by remember { mutableStateOf(prefs.defaultWhatsAppMessage) }
    var folderUri by remember { mutableStateOf(prefs.recordingFolderUri) }
    var autoSync by remember { mutableStateOf(prefs.autoSyncEnabled) }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            prefs.recordingFolderUri = uri.toString()
            folderUri = uri.toString()
            Toast.makeText(context, "Recording folder connected!", Toast.LENGTH_SHORT).show()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("App Configuration", fontSize = 20.sp, fontWeight = FontWeight.Bold)

        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = { Text("Gemini API Key (from Google AI Studio)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = prefix,
                onValueChange = { prefix = it },
                label = { Text("Name Prefix") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = countryCode,
                onValueChange = { countryCode = it },
                label = { Text("Country Code") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }

        OutlinedTextField(
            value = waTemplate,
            onValueChange = { waTemplate = it },
            label = { Text("Default WhatsApp Message ({name}, {product})") },
            minLines = 3,
            modifier = Modifier.fillMaxWidth()
        )

        Button(
            onClick = {
                prefs.geminiApiKey = apiKey
                prefs.contactPrefix = prefix
                prefs.countryCode = countryCode
                prefs.defaultWhatsAppMessage = waTemplate
                Toast.makeText(context, "Settings saved!", Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Save Settings")
        }

        HorizontalDivider()

        Text("Xiaomi Call Recording Folder", fontWeight = FontWeight.SemiBold)
        Text(
            if (folderUri.isBlank()) "Not selected yet. Tap below and pick MIUI > sound_recorder > call_rec"
            else "Connected: $folderUri",
            fontSize = 12.sp,
            color = Color.Gray
        )
        OutlinedButton(
            onClick = { folderPicker.launch(null) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.FolderOpen, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Select Xiaomi Recording Folder")
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Auto-Scan & Reminder Pop-Ups")
            Switch(
                checked = autoSync,
                onCheckedChange = {
                    autoSync = it
                    prefs.autoSyncEnabled = it
                    if (it) {
                        RecordingSyncWorker.schedule(context)
                        DailyFollowUpDigestWorker.schedule(context)
                    } else {
                        RecordingSyncWorker.cancel(context)
                    }
                }
            )
        }
    }
}
