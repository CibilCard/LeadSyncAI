package com.leadsync.ai

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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

private val NavyDark = Color(0xFF0B1F3A)
private val NavyCard = Color(0xFF132C4E)
private val NavyBorder = Color(0xFF23416B)
private val BrandBlue = Color(0xFF1A56DB)
private val WhatsAppGreen = Color(0xFF25D366)
private val PageBg = Color(0xFFF3F6FA)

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
                    primary = BrandBlue,
                    secondary = Color(0xFF0E9F6E),
                    background = PageBg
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
        if (openTab in 0..4) {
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
    var selectedLeadPhoneKey by remember { mutableStateOf<String?>(null) }
    var statusBanner by remember { mutableStateOf("") }
    var isBusy by remember { mutableStateOf(false) }

    LaunchedEffect(initialTab) { selectedTab = initialTab }

    val welcomePendingCount = remember(leads) { leads.count { it.welcomePending } }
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

    LaunchedEffect(sharedAudioUri) {
        if (sharedAudioUri != null) {
            selectedTab = 3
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
                            res.followUpDate, res.summary, res.nextAction, res.suggestedWhatsAppReply, name, System.currentTimeMillis()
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

    // Full-Screen Lead Workspace when a lead is tapped!
    val activeLead = remember(leads, selectedLeadPhoneKey) {
        selectedLeadPhoneKey?.let { key -> leads.find { it.phoneKey == key } }
    }

    if (activeLead != null) {
        BackHandler { selectedLeadPhoneKey = null }
        LeadFullDetailScreen(
            lead = activeLead,
            prefs = prefs,
            dao = dao,
            onBack = { selectedLeadPhoneKey = null },
            onSaveManualNote = { note ->
                scope.launch(Dispatchers.IO) {
                    dao.updateManualNote(activeLead.phoneKey, note)
                }
                Toast.makeText(context, "Note saved!", Toast.LENGTH_SHORT).show()
            },
            onSendWelcome = {
                WhatsAppHelper.openWhatsAppChat(context, activeLead, useWelcomeTemplate = true)
                scope.launch(Dispatchers.IO) { dao.setWelcomePending(activeLead.phoneKey, false) }
            },
            onScheduleReminder = { delayMin, label ->
                scope.launch(Dispatchers.IO) {
                    val triggerAt = System.currentTimeMillis() + delayMin * 60_000L
                    dao.updateFollowUpReminder(activeLead.phoneKey, true, label, triggerAt)
                }
                SingleReminderWorker.scheduleAfterMinutes(
                    context = context,
                    phoneKey = activeLead.phoneKey,
                    contactName = activeLead.formattedContactName,
                    summary = activeLead.callSummary.ifBlank { activeLead.csvRemark },
                    delayMinutes = delayMin
                )
                Toast.makeText(context, "Pop-Up Reminder set ($label)", Toast.LENGTH_SHORT).show()
            },
            onClearFollowUp = {
                scope.launch(Dispatchers.IO) {
                    dao.updateFollowUpReminder(activeLead.phoneKey, false, "", 0L)
                }
                Toast.makeText(context, "Follow-up marked done", Toast.LENGTH_SHORT).show()
            }
        )
        return
    }

    Scaffold(
        bottomBar = {
            NavigationBar(containerColor = Color.White, tonalElevation = 4.dp) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.People, contentDescription = null) },
                    label = { Text("Leads", fontSize = 11.sp, maxLines = 1) }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = {
                        BadgedBox(badge = { if (welcomePendingCount > 0) Badge { Text("$welcomePendingCount") } }) {
                            Icon(Icons.Default.MarkChatUnread, contentDescription = null)
                        }
                    },
                    label = { Text("Welcome", fontSize = 11.sp, maxLines = 1) }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = {
                        BadgedBox(badge = { if (followUpAndPositiveCount > 0) Badge { Text("$followUpAndPositiveCount") } }) {
                            Icon(Icons.Default.NotificationsActive, contentDescription = null)
                        }
                    },
                    label = { Text("Follow-Up", fontSize = 11.sp, maxLines = 1) }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Default.Sync, contentDescription = null) },
                    label = { Text("Sync & AI", fontSize = 11.sp, maxLines = 1) }
                )
                NavigationBarItem(
                    selected = selectedTab == 4,
                    onClick = { selectedTab = 4 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("Settings", fontSize = 11.sp, maxLines = 1) }
                )
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize().background(PageBg)) {
            when (selectedTab) {
                0 -> LeadsExecutiveScreen(
                    leads = leads,
                    onSelectLead = { selectedLeadPhoneKey = it.phoneKey },
                    onExportClick = {
                        if (leads.isEmpty()) Toast.makeText(context, "No leads to export", Toast.LENGTH_SHORT).show()
                        else ExcelCsvExporter.exportAndShare(context, leads)
                    }
                )
                1 -> WelcomeQueueScreen(
                    leads = leads,
                    onSelectLead = { selectedLeadPhoneKey = it.phoneKey },
                    onSendWelcome = { lead ->
                        WhatsAppHelper.openWhatsAppChat(context, lead, useWelcomeTemplate = true)
                        scope.launch(Dispatchers.IO) { dao.setWelcomePending(lead.phoneKey, false) }
                    },
                    onClearAllWelcome = {
                        scope.launch(Dispatchers.IO) { dao.clearAllWelcomePending() }
                        Toast.makeText(context, "All marked as Welcome Sent", Toast.LENGTH_SHORT).show()
                    }
                )
                2 -> FollowUpPositiveScreen(
                    leads = leads,
                    onSelectLead = { selectedLeadPhoneKey = it.phoneKey },
                    onMarkDone = { lead ->
                        scope.launch(Dispatchers.IO) {
                            dao.updateFollowUpReminder(lead.phoneKey, false, "", 0L)
                        }
                        Toast.makeText(context, "Follow-up cleared for ${lead.customerName}", Toast.LENGTH_SHORT).show()
                    }
                )
                3 -> SyncControlScreen(
                    leads = leads,
                    isBusy = isBusy,
                    statusBanner = statusBanner,
                    onImportSpreadsheet = { uri ->
                        scope.launch {
                            isBusy = true
                            statusBanner = "Reading Excel/CSV..."
                            withContext(Dispatchers.IO) {
                                try {
                                    val hadExisting = dao.getAllLeads().isNotEmpty()
                                    val parsed = SpreadsheetParser.parseUri(
                                        context, uri, prefs.contactPrefix, prefs.countryCode
                                    )
                                    var newCount = 0
                                    var updatedCount = 0
                                    val toUpsert = parsed.leads.map { incoming ->
                                        val existing = dao.getLeadByPhone(incoming.phoneKey)
                                        if (existing == null) {
                                            newCount++
                                            val needsWelcome = incoming.leadBucket != LeadBucket.EXPIRED &&
                                                incoming.leadBucket != LeadBucket.REJECTED &&
                                                incoming.leadBucket != LeadBucket.SALE_COMPLETED
                                            incoming.copy(welcomePending = needsWelcome)
                                        } else {
                                            updatedCount++
                                            existing.copy(
                                                leadId = incoming.leadId.ifBlank { existing.leadId },
                                                csvLeadStatus = incoming.csvLeadStatus,
                                                csvSubStatus = incoming.csvSubStatus,
                                                csvRemark = incoming.csvRemark,
                                                leadBucket = incoming.leadBucket,
                                                leadPayout = incoming.leadPayout,
                                                leadStartDate = incoming.leadStartDate.ifBlank { existing.leadStartDate },
                                                leadStartEpochMillis = if (incoming.leadStartEpochMillis > 0) incoming.leadStartEpochMillis else existing.leadStartEpochMillis,
                                                leadLastUpdateDate = incoming.leadLastUpdateDate,
                                                daysLeftToExpiry = incoming.daysLeftToExpiry,
                                                aging = incoming.aging,
                                                updatedAt = System.currentTimeMillis()
                                            )
                                        }
                                    }
                                    dao.upsertLeads(toUpsert)
                                    val welcomeMsg = if (hadExisting && newCount > 0) "\n$newCount new leads added to Welcome tab!" else ""
                                    statusBanner = "Imported $newCount new leads, updated $updatedCount existing leads (skipped ${parsed.skippedRows}).$welcomeMsg"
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
                        if (leads.isEmpty()) Toast.makeText(context, "No leads to export", Toast.LENGTH_SHORT).show()
                        else ExcelCsvExporter.exportAndShare(context, leads)
                    }
                )
                4 -> SettingsScreen(prefs = prefs)
            }
        }
    }
}

@Composable
fun LeadsExecutiveScreen(
    leads: List<LeadEntity>,
    onSelectLead: (LeadEntity) -> Unit,
    onExportClick: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf("ALL") }

    val saleDoneCount = leads.count { it.leadBucket == LeadBucket.SALE_COMPLETED }
    val fdCreatedCount = leads.count { it.leadBucket == LeadBucket.FD_CREATED }
    val fdPendingCount = leads.count { it.leadBucket == LeadBucket.FD_PENDING }
    val linkSharedCount = leads.count { it.leadBucket == LeadBucket.LINK_SHARED }
    val rejectedCount = leads.count { it.leadBucket == LeadBucket.REJECTED }
    val expiredCount = leads.count { it.leadBucket == LeadBucket.EXPIRED }
    val expiringSoonCount = leads.count {
        it.daysLeftToExpiry in 1..5 &&
            it.leadBucket != LeadBucket.SALE_COMPLETED &&
            it.leadBucket != LeadBucket.EXPIRED
    }

    val filtered = leads.filter { lead ->
        val matchesSearch = search.isBlank() ||
            lead.customerName.contains(search, ignoreCase = true) ||
            lead.phoneKey.contains(search) ||
            lead.leadId.contains(search) ||
            lead.callSummary.contains(search, ignoreCase = true) ||
            lead.csvRemark.contains(search, ignoreCase = true)

        val matchesFilter = when (selectedFilter) {
            LeadBucket.SALE_COMPLETED -> lead.leadBucket == LeadBucket.SALE_COMPLETED
            LeadBucket.FD_CREATED -> lead.leadBucket == LeadBucket.FD_CREATED
            LeadBucket.FD_PENDING -> lead.leadBucket == LeadBucket.FD_PENDING
            LeadBucket.LINK_SHARED -> lead.leadBucket == LeadBucket.LINK_SHARED
            LeadBucket.REJECTED -> lead.leadBucket == LeadBucket.REJECTED
            LeadBucket.EXPIRED -> lead.leadBucket == LeadBucket.EXPIRED
            "EXPIRING_SOON" -> lead.daysLeftToExpiry in 1..5 &&
                lead.leadBucket != LeadBucket.SALE_COMPLETED &&
                lead.leadBucket != LeadBucket.EXPIRED
            else -> true
        }
        matchesSearch && matchesFilter
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Executive Dark Navy Hero Header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(NavyDark)
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("My Leads", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Surface(color = BrandBlue, shape = RoundedCornerShape(20.dp)) {
                        Text(
                            "${leads.size}",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
                        )
                    }
                    Text("v3.2", color = Color(0xFF93C5FD), fontSize = 11.sp)
                }
                TextButton(
                    onClick = onExportClick,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, tint = Color(0xFF60A5FA), modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Export", color = Color(0xFF60A5FA), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(Modifier.height(10.dp))

            // Scrollable Navy KPI Bar (6 exact separated stages)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                NavyKpiTile("Sale Done", saleDoneCount, Color(0xFF34D399), selectedFilter == LeadBucket.SALE_COMPLETED) {
                    selectedFilter = if (selectedFilter == LeadBucket.SALE_COMPLETED) "ALL" else LeadBucket.SALE_COMPLETED
                }
                NavyKpiTile("FD Created", fdCreatedCount, Color(0xFF38BDF8), selectedFilter == LeadBucket.FD_CREATED) {
                    selectedFilter = if (selectedFilter == LeadBucket.FD_CREATED) "ALL" else LeadBucket.FD_CREATED
                }
                NavyKpiTile("FD Pending", fdPendingCount, Color(0xFFFBBF24), selectedFilter == LeadBucket.FD_PENDING) {
                    selectedFilter = if (selectedFilter == LeadBucket.FD_PENDING) "ALL" else LeadBucket.FD_PENDING
                }
                NavyKpiTile("Link Shared", linkSharedCount, Color(0xFF60A5FA), selectedFilter == LeadBucket.LINK_SHARED) {
                    selectedFilter = if (selectedFilter == LeadBucket.LINK_SHARED) "ALL" else LeadBucket.LINK_SHARED
                }
                NavyKpiTile("Rejected", rejectedCount, Color(0xFFF87171), selectedFilter == LeadBucket.REJECTED) {
                    selectedFilter = if (selectedFilter == LeadBucket.REJECTED) "ALL" else LeadBucket.REJECTED
                }
                NavyKpiTile("Expired", expiredCount, Color(0xFF9CA3AF), selectedFilter == LeadBucket.EXPIRED) {
                    selectedFilter = if (selectedFilter == LeadBucket.EXPIRED) "ALL" else LeadBucket.EXPIRED
                }
            }

            Spacer(Modifier.height(10.dp))

            // Sleek Integrated Search Bar
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Search by Name, Number, LeadId...", color = Color(0xFF94A3B8), fontSize = 14.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = Color(0xFF94A3B8)) },
                trailingIcon = {
                    if (search.isNotBlank()) {
                        IconButton(onClick = { search = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear", tint = Color(0xFF94A3B8))
                        }
                    }
                },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color(0xFF60A5FA),
                    unfocusedBorderColor = NavyBorder,
                    focusedContainerColor = NavyCard,
                    unfocusedContainerColor = NavyCard
                ),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Quick Filter Chips Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.White)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val chips = listOf(
                "ALL" to "All Latest (${leads.size})",
                LeadBucket.FD_PENDING to "FD Pending ($fdPendingCount)",
                LeadBucket.FD_CREATED to "FD Created ($fdCreatedCount)",
                LeadBucket.SALE_COMPLETED to "Sale Done ($saleDoneCount)",
                LeadBucket.LINK_SHARED to "Link Shared ($linkSharedCount)",
                "EXPIRING_SOON" to "Expiring ≤5d ($expiringSoonCount)",
                LeadBucket.REJECTED to "Rejected ($rejectedCount)",
                LeadBucket.EXPIRED to "Expired ($expiredCount)"
            )
            chips.forEach { (key, label) ->
                FilterChip(
                    selected = selectedFilter == key,
                    onClick = { selectedFilter = key },
                    label = { Text(label, fontSize = 12.sp) }
                )
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(filtered, key = { it.phoneKey }) { lead ->
                ExecutiveLeadCard(lead = lead, onClick = { onSelectLead(lead) })
            }
        }
    }
}

@Composable
fun NavyKpiTile(label: String, count: Int, accent: Color, selected: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.width(86.dp).clickable(onClick = onClick),
        color = if (selected) Color(0xFF1D4ED8) else NavyCard,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (selected) Color(0xFF93C5FD) else NavyBorder)
    ) {
        Column(modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(count.toString(), color = accent, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(label, color = Color(0xFFCBD5E1), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun InitialsAvatar(name: String, sizeDp: Int = 44) {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    val initials = when {
        parts.size >= 2 -> "${parts[0].first().uppercaseChar()}${parts[1].first().uppercaseChar()}"
        parts.size == 1 -> parts[0].take(2).uppercase()
        else -> "LD"
    }
    val palette = listOf(
        Color(0xFFE9D5FF) to Color(0xFF6B21A8),
        Color(0xFFFECDD3) to Color(0xFF9F1239),
        Color(0xFFBFDBFE) to Color(0xFF1E40AF),
        Color(0xFFA7F3D0) to Color(0xFF065F46),
        Color(0xFFFDE68A) to Color(0xFF92400E)
    )
    val (bg, fg) = palette[kotlin.math.abs(name.hashCode()) % palette.size]
    Box(
        modifier = Modifier.size(sizeDp.dp).clip(RoundedCornerShape(10.dp)).background(bg),
        contentAlignment = Alignment.Center
    ) {
        Text(initials, color = fg, fontWeight = FontWeight.Bold, fontSize = (sizeDp / 3).sp)
    }
}

@Composable
fun ExecutiveLeadCard(
    lead: LeadEntity,
    onClick: () -> Unit,
    showDoneButton: Boolean = false,
    onMarkDone: () -> Unit = {}
) {
    val context = LocalContext.current
    val (calloutBg, calloutTitleColor) = when (lead.leadBucket) {
        LeadBucket.SALE_COMPLETED -> Color(0xFFE6F9EE) to Color(0xFF065F46)
        LeadBucket.FD_CREATED -> Color(0xFFE0F2FE) to Color(0xFF0369A1)
        LeadBucket.FD_PENDING -> Color(0xFFFEF3C7) to Color(0xFF92400E)
        LeadBucket.REJECTED -> Color(0xFFFEE2E2) to Color(0xFF991B1B)
        LeadBucket.EXPIRED -> Color(0xFFF3F4F6) to Color(0xFF374151)
        else -> Color(0xFFEFF6FF) to Color(0xFF1E40AF)
    }

    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = RoundedCornerShape(14.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    InitialsAvatar(lead.customerName)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(lead.formattedContactName, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(lead.mobileWithCode, fontSize = 12.sp, color = Color(0xFF64748B))
                        if (lead.productName.isNotBlank()) {
                            Text(lead.productName, fontSize = 11.sp, color = BrandBlue, fontWeight = FontWeight.Medium, maxLines = 1)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilledIconButton(
                        onClick = { WhatsAppHelper.openWhatsAppChat(context, lead) },
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = WhatsAppGreen),
                        modifier = Modifier.size(38.dp)
                    ) {
                        Icon(Icons.Default.Chat, contentDescription = "WhatsApp", tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                    FilledIconButton(
                        onClick = {
                            context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${lead.mobileWithCode}")))
                        },
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = NavyDark),
                        modifier = Modifier.size(38.dp)
                    ) {
                        Icon(Icons.Default.Call, contentDescription = "Call", tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // Color-coded Stage Callout Box
            Surface(color = calloutBg, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = bucketDisplayName(lead.leadBucket),
                            color = calloutTitleColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                        SentimentBadge(lead.aiSentiment)
                    }
                    if (lead.csvRemark.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(lead.csvRemark, fontSize = 12.sp, color = Color(0xFF334155), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            if (lead.callSummary.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Surface(color = Color(0xFFF8FAFC), shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, Color(0xFFE2E8F0)), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Text("AI Call Summary", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = BrandBlue)
                        Text(lead.callSummary, fontSize = 12.sp, color = Color(0xFF1E293B), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Start: ${lead.leadStartDate.substringBefore(" ").ifBlank { "-" }}",
                    fontSize = 11.sp,
                    color = Color(0xFF64748B)
                )
                Text(
                    if (lead.daysLeftToExpiry > 0) "Expires in ${lead.daysLeftToExpiry} days" else "Expiry: 0d",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (lead.daysLeftToExpiry in 1..5) Color(0xFFDC2626) else Color(0xFF475569)
                )
            }

            if (showDoneButton) {
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = onMarkDone, contentPadding = PaddingValues(0.dp)) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Mark Follow-Up Done", fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
fun LeadFullDetailScreen(
    lead: LeadEntity,
    prefs: AppPrefs,
    dao: com.leadsync.ai.data.LeadDao,
    onBack: () -> Unit,
    onSaveManualNote: (String) -> Unit,
    onSendWelcome: () -> Unit,
    onScheduleReminder: (Long, String) -> Unit,
    onClearFollowUp: () -> Unit
) {
    val context = LocalContext.current
    var noteDraft by remember(lead.phoneKey, lead.manualNote) { mutableStateOf(lead.manualNote) }

    Column(modifier = Modifier.fillMaxSize().background(PageBg)) {
        // Dark Navy Hero Detail Header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(NavyDark)
                .padding(horizontal = 14.dp, vertical = 14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(NavyCard)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledIconButton(
                        onClick = { WhatsAppHelper.openWhatsAppChat(context, lead) },
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = WhatsAppGreen)
                    ) {
                        Icon(Icons.Default.Chat, contentDescription = "WhatsApp", tint = Color.White)
                    }
                    FilledIconButton(
                        onClick = {
                            context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${lead.mobileWithCode}")))
                        },
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = BrandBlue)
                    ) {
                        Icon(Icons.Default.Call, contentDescription = "Call", tint = Color.White)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                InitialsAvatar(lead.customerName, sizeDp = 48)
                Column {
                    Text(lead.formattedContactName, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(lead.mobileWithCode, color = Color(0xFFCBD5E1), fontSize = 13.sp)
                }
            }

            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = NavyBorder)
            Spacer(Modifier.height(10.dp))

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text(lead.productName.ifBlank { "Lead" }, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text("Start: ${lead.leadStartDate}", color = Color(0xFF94A3B8), fontSize = 11.sp)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("Lead ID ${lead.leadId.ifBlank { "-" }}", color = Color(0xFFCBD5E1), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text(
                        if (lead.daysLeftToExpiry > 0) "Expires in ${lead.daysLeftToExpiry} days" else "Expired / 0 days",
                        color = if (lead.daysLeftToExpiry in 1..5) Color(0xFFFCA5A5) else Color(0xFF94A3B8),
                        fontSize = 11.sp
                    )
                }
            }
        }

        // Scrollable Body
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. AI Conversation Intelligence Card
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(14.dp)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("AI CALL INTELLIGENCE", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = BrandBlue)
                        SentimentBadge(lead.aiSentiment)
                    }
                    if (lead.callSummary.isNotBlank()) {
                        Text(lead.callSummary, fontSize = 14.sp, color = Color(0xFF0F172A))
                        if (lead.nextAction.isNotBlank()) {
                            Text("Next Step: ${lead.nextAction}", fontSize = 13.sp, color = BrandBlue, fontWeight = FontWeight.SemiBold)
                        }
                        if (lead.followUpDate.isNotBlank()) {
                            Text("Callback: ${lead.followUpDate}", fontSize = 12.sp, color = Color(0xFFB45309), fontWeight = FontWeight.Medium)
                        }
                    } else {
                        Text("अभी इस नंबर की कोई कॉल रिकॉर्डिंग एनालाइज़ नहीं हुई है। कॉल करने के बाद Sync & AI से समरी यहाँ अपने आप आ जाएगी।", fontSize = 13.sp, color = Color(0xFF64748B))
                    }
                }
            }

            // 1B. AI Smart WhatsApp Draft (100% Ban-Safe Human-in-the-Loop)
            val detailScope = rememberCoroutineScope()
            var queryInput by remember(lead.phoneKey, lead.lastWhatsAppQuery) { mutableStateOf(lead.lastWhatsAppQuery) }
            var draftText by remember(lead.phoneKey, lead.suggestedWhatsAppReply) { mutableStateOf(lead.suggestedWhatsAppReply) }
            var generatingDraft by remember { mutableStateOf(false) }

            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(14.dp)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("AI WHATSAPP SMART REPLY (BAN-SAFE)", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF059669))
                    OutlinedTextField(
                        value = queryInput,
                        onValueChange = { queryInput = it },
                        label = { Text("Customer WhatsApp Query (Auto-captured or paste)") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = {
                            detailScope.launch {
                                generatingDraft = true
                                try {
                                    val generated = withContext(Dispatchers.IO) {
                                        val kb = dao.getRecentKnowledgeEntries().take(8)
                                            .joinToString("\n") { "Q: ${it.customerQuestionOrObjection} -> A: ${it.recommendedResponse}" }
                                        GeminiAudioAnalyzer.generateWhatsAppReplyDraft(
                                            leadName = lead.customerName,
                                            productName = lead.productName,
                                            callSummary = lead.callSummary,
                                            csvRemark = lead.csvRemark,
                                            customerQuery = queryInput.ifBlank { "Customer wants details after our call" },
                                            knowledgeSnippets = kb,
                                            apiKey = prefs.geminiApiKey,
                                            model = prefs.geminiModel
                                        )
                                    }
                                    if (generated.isNotBlank()) {
                                        draftText = generated
                                        withContext(Dispatchers.IO) {
                                            dao.updateWhatsAppQueryAndDraft(lead.phoneKey, queryInput, generated)
                                        }
                                    }
                                } catch (e: Exception) {
                                    Toast.makeText(context, "Draft error: ${e.message}", Toast.LENGTH_SHORT).show()
                                }
                                generatingDraft = false
                            }
                        },
                        enabled = !generatingDraft,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (generatingDraft) "Drafting with Gemini..." else "Generate AI Reply Draft from Call + KB")
                    }
                    OutlinedTextField(
                        value = draftText,
                        onValueChange = { draftText = it },
                        label = { Text("Suggested WhatsApp Reply (Review & Send)") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            WhatsAppHelper.openWhatsAppChat(
                                context,
                                lead,
                                customMessage = draftText.ifBlank { null }
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = WhatsAppGreen),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Chat, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Open Draft in WhatsApp (1-Tap Send)")
                    }
                }
            }

            // 2. Visual Vertical Lead Progress Timeline
            Text("LEAD PROGRESS", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF475569))

            val stageRank = when (lead.leadBucket) {
                LeadBucket.LINK_SHARED -> 1
                LeadBucket.FD_PENDING -> 2
                LeadBucket.FD_CREATED -> 3
                LeadBucket.SALE_COMPLETED -> 4
                else -> 0
            }

            TimelineStepCard(
                icon = Icons.Default.Link,
                title = "LINK SHARED",
                subtitle = lead.leadStartDate.ifBlank { "Application link shared with customer" },
                active = stageRank >= 1,
                highlighted = stageRank == 1
            )
            TimelineStepCard(
                icon = Icons.Default.Description,
                title = "APPLICATION / FD IN-PROGRESS",
                subtitle = if (lead.leadBucket == LeadBucket.FD_PENDING && lead.csvRemark.isNotBlank()) lead.csvRemark else "KYC, Bank Verification & FD payment stage",
                active = stageRank >= 2,
                highlighted = stageRank == 2
            )
            TimelineStepCard(
                icon = Icons.Default.AccountBalance,
                title = "FD CREATED (ACTIVATION PENDING)",
                subtitle = if (lead.leadBucket == LeadBucket.FD_CREATED && lead.csvRemark.isNotBlank()) lead.csvRemark else "Customer FD payment successful — complete card activation",
                active = stageRank >= 3,
                highlighted = stageRank == 3
            )
            TimelineStepCard(
                icon = Icons.Default.CheckCircle,
                title = "SALE COMPLETED",
                subtitle = if (lead.leadBucket == LeadBucket.SALE_COMPLETED) "Card Approved / Sale Complete • Payout: ₹${lead.leadPayout}" else "Final approval & payout stage",
                active = stageRank >= 4,
                highlighted = stageRank == 4
            )

            // 3. Quick Reminder & Welcome Actions
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(14.dp)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("QUICK FOLLOW-UP & REMINDER", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF475569))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { onScheduleReminder(60, "In 1 Hr") }, modifier = Modifier.weight(1f)) { Text("+1 Hr", fontSize = 12.sp) }
                        OutlinedButton(onClick = { onScheduleReminder(180, "In 3 Hr") }, modifier = Modifier.weight(1f)) { Text("+3 Hr", fontSize = 12.sp) }
                        OutlinedButton(onClick = { onScheduleReminder(1440, "Tomorrow") }, modifier = Modifier.weight(1f)) { Text("Tomorrow", fontSize = 12.sp) }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onSendWelcome,
                            colors = ButtonDefaults.buttonColors(containerColor = WhatsAppGreen),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Send Welcome WA", fontSize = 12.sp)
                        }
                        if (lead.followUpRequired) {
                            OutlinedButton(onClick = onClearFollowUp, modifier = Modifier.weight(1f)) {
                                Text("Mark Done", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            // 4. Personal Manual Note (No Excel needed!)
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(14.dp)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("MY PERSONAL NOTE", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF475569))
                    OutlinedTextField(
                        value = noteDraft,
                        onValueChange = { noteDraft = it },
                        placeholder = { Text("Write quick personal note about this lead...") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(onClick = { onSaveManualNote(noteDraft) }, modifier = Modifier.align(Alignment.End)) {
                        Text("Save Note")
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
fun TimelineStepCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    active: Boolean,
    highlighted: Boolean
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = if (highlighted) BorderStroke(1.5.dp, BrandBlue) else null,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (active) Color(0xFFDBEAFE) else Color(0xFFF1F5F9)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (active) BrandBlue else Color(0xFF94A3B8),
                    modifier = Modifier.size(20.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (active) Color(0xFF0F172A) else Color(0xFF64748B)
                )
                Spacer(Modifier.height(3.dp))
                Text(subtitle, fontSize = 12.sp, color = Color(0xFF475569))
            }
        }
    }
}

fun bucketDisplayName(bucket: String): String = when (bucket) {
    LeadBucket.SALE_COMPLETED -> "Sale Completed"
    LeadBucket.FD_CREATED -> "FD Created (Activation Pending)"
    LeadBucket.FD_PENDING -> "FD Pending / In-Progress"
    LeadBucket.REJECTED -> "Rejected"
    LeadBucket.EXPIRED -> "Lead Expired"
    else -> "Link Shared"
}

@Composable
fun WelcomeQueueScreen(
    leads: List<LeadEntity>,
    onSelectLead: (LeadEntity) -> Unit,
    onSendWelcome: (LeadEntity) -> Unit,
    onClearAllWelcome: () -> Unit
) {
    val pendingLeads = remember(leads) { leads.filter { it.welcomePending } }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(NavyDark)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("New Leads Welcome", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text("${pendingLeads.size} waiting for 1-to-1 Welcome WhatsApp", color = Color(0xFF94A3B8), fontSize = 12.sp)
            }
            if (pendingLeads.isNotEmpty()) {
                TextButton(onClick = onClearAllWelcome) {
                    Text("Mark All Sent", color = Color(0xFF60A5FA), fontSize = 12.sp)
                }
            }
        }

        if (pendingLeads.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    "सभी नई लीड्स को Welcome Message भेजा जा चुका है!\nकल की नई Excel/CSV अपलोड करते ही नई लीड्स यहाँ दिखेंगी।",
                    color = Color.Gray,
                    fontSize = 14.sp
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(pendingLeads, key = { it.phoneKey }) { lead ->
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable { onSelectLead(lead) },
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                        shape = RoundedCornerShape(12.dp),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp).fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                InitialsAvatar(lead.customerName, sizeDp = 40)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(lead.formattedContactName, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${lead.mobileWithCode} • ${lead.leadStartDate.substringBefore(" ")}", fontSize = 11.sp, color = Color.Gray)
                                    Text(bucketDisplayName(lead.leadBucket), fontSize = 11.sp, color = BrandBlue, fontWeight = FontWeight.Medium)
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Button(
                                onClick = { onSendWelcome(lead) },
                                colors = ButtonDefaults.buttonColors(containerColor = WhatsAppGreen),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Icon(Icons.Default.Chat, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Welcome", fontSize = 12.sp)
                            }
                        }
                    }
                }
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

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(NavyDark)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Follow-Up & Positive", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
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
                Icon(Icons.Default.Notifications, contentDescription = null, tint = Color(0xFF60A5FA), modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Test Pop-Up", color = Color(0xFF60A5FA), fontSize = 12.sp)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("ALL" to "All (${targetLeads.size})", "FOLLOWUP" to "Follow-Up", "POSITIVE" to "Positive", "CALLBACK" to "Callback").forEach { (k, lbl) ->
                FilterChip(selected = subFilter == k, onClick = { subFilter = k }, label = { Text(lbl, fontSize = 12.sp) })
            }
        }

        if (targetLeads.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    "अभी कोई Positive या Follow-Up लीड नहीं है।\nकॉल रिकॉर्डिंग सिंक करें या किसी लीड के अंदर रिमाइंडर सेट करें।",
                    color = Color.Gray,
                    fontSize = 14.sp
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(targetLeads, key = { it.phoneKey }) { lead ->
                    ExecutiveLeadCard(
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
fun SentimentBadge(sentiment: String) {
    val (bg, fg) = when (sentiment) {
        "POSITIVE" -> Color(0xFFD1FAE5) to Color(0xFF065F46)
        "NEGATIVE" -> Color(0xFFFEE2E2) to Color(0xFF991B1B)
        "CALLBACK" -> Color(0xFFE0E7FF) to Color(0xFF3730A3)
        "NEUTRAL" -> Color(0xFFF3F4F6) to Color(0xFF374151)
        else -> Color(0xFFF1F5F9) to Color(0xFF64748B)
    }
    Surface(color = bg, shape = RoundedCornerShape(6.dp)) {
        Text(
            sentiment,
            color = fg,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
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

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxWidth().background(NavyDark).padding(16.dp)) {
            Text("Sync & AI Automation", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        }

        Column(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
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
}

@Composable
fun SettingsScreen(prefs: AppPrefs) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var apiKey by remember { mutableStateOf(prefs.geminiApiKey) }
    var modelName by remember { mutableStateOf(prefs.geminiModel) }
    var prefix by remember { mutableStateOf(prefs.contactPrefix) }
    var countryCode by remember { mutableStateOf(prefs.countryCode) }
    var welcomeTemplate by remember { mutableStateOf(prefs.welcomeWhatsAppMessage) }
    var waTemplate by remember { mutableStateOf(prefs.defaultWhatsAppMessage) }
    var folderUri by remember { mutableStateOf(prefs.recordingFolderUri) }
    var autoSync by remember { mutableStateOf(prefs.autoSyncEnabled) }
    var testResult by remember { mutableStateOf("") }
    var isTesting by remember { mutableStateOf(false) }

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

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxWidth().background(NavyDark).padding(16.dp)) {
            Text("Settings (LeadSync AI v3.2)", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        }

        Column(
            modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("Gemini API Key (Google AI Studio)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = modelName,
                onValueChange = { modelName = it },
                label = { Text("Gemini Model") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("gemini-3.5-flash-lite", "gemini-3.6-flash", "gemini-3.8-flash").forEach { m ->
                    FilterChip(
                        selected = modelName == m,
                        onClick = { modelName = m },
                        label = { Text(m, fontSize = 11.sp) }
                    )
                }
            }

            OutlinedButton(
                onClick = {
                    scope.launch {
                        isTesting = true
                        testResult = "Testing Gemini API connection..."
                        val (ok, msg) = withContext(Dispatchers.IO) {
                            GeminiAudioAnalyzer.testApiConnection(apiKey.trim(), modelName.trim())
                        }
                        if (ok && msg.contains("Working model: ")) {
                            val working = msg.substringAfter("Working model: ").trim()
                            modelName = working
                            prefs.geminiApiKey = apiKey
                            prefs.geminiModel = working
                        }
                        testResult = (if (ok) "OK: " else "ERR: ") + msg
                        isTesting = false
                    }
                },
                enabled = !isTesting,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (isTesting) "Testing..." else "Test & Auto-Select Working Gemini Model")
            }

            if (testResult.isNotBlank()) {
                Text(testResult, fontSize = 12.sp, color = if (testResult.startsWith("OK:")) Color(0xFF065F46) else Color(0xFF991B1B))
            }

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
                value = welcomeTemplate,
                onValueChange = { welcomeTemplate = it },
                label = { Text("Welcome WhatsApp Message ({name}, {product})") },
                minLines = 3,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = waTemplate,
                onValueChange = { waTemplate = it },
                label = { Text("Follow-Up WhatsApp Message ({name}, {product})") },
                minLines = 3,
                modifier = Modifier.fillMaxWidth()
            )

            Button(
                onClick = {
                    prefs.geminiApiKey = apiKey
                    prefs.geminiModel = modelName.ifBlank { "gemini-3.5-flash-lite" }
                    prefs.contactPrefix = prefix
                    prefs.countryCode = countryCode
                    prefs.welcomeWhatsAppMessage = welcomeTemplate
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

            HorizontalDivider()

            Text("WhatsApp AI Query Reader & Knowledge Base", fontWeight = FontWeight.SemiBold)
            Text(
                "100% Ban-Safe: Reads only WhatsApp notifications from your saved Leads to draft replies. Never auto-sends.",
                fontSize = 12.sp,
                color = Color.Gray
            )
            OutlinedButton(
                onClick = {
                    context.startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.NotificationsActive, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Enable WhatsApp Notification Access")
            }

            OutlinedButton(
                onClick = {
                    scope.launch {
                        val entries = withContext(Dispatchers.IO) {
                            AppDatabase.getInstance(context).leadDao().getAllKnowledgeEntries()
                        }
                        if (entries.isEmpty()) {
                            Toast.makeText(context, "Knowledge Base is empty yet. Analyze some calls first!", Toast.LENGTH_SHORT).show()
                        } else {
                            ExcelCsvExporter.exportKnowledgeBaseJsonl(context, entries)
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Download, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Export AI Knowledge Base (JSONL for Future Agent)")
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
}
