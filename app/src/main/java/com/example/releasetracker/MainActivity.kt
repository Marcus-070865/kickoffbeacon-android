@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
package com.example.releasetracker

import android.os.Bundle
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.foundation.LocalIndication
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialSession = intent?.data?.getQueryParameter("session_id")
        setContent {
            CompositionLocalProvider(LocalIndication provides ripple(color = Color(0xFFFACC15))) {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF10B981),
                    background = Color(0xFF090D16),
                    surface = Color(0xFF111827),
                    onSurface = Color.White
                )
            ) {
                KickoffBeaconApp(initialSession)
            }
        }
                }
        }
}

@Composable
fun KickoffBeaconApp(initialSessionId: String? = null) {
    val context = LocalContext.current
    var selectedComp by remember { mutableStateOf(FootballComp.PL) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var ukTvOnly by remember { mutableStateOf(false) }
    var banner by remember { mutableStateOf<String?>(null) }
    var clubAlertsEnabled by remember { mutableStateOf(ClubNotificationPrefs.isEnabled(context)) }
    val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) { ClubNotificationPrefs.setEnabled(context, true); clubAlertsEnabled = true; banner = "On-device My Clubs matchday alerts enabled (zero data collected)." } }
    var isSearchOpen by remember { mutableStateOf(false) }

    var matches by remember { mutableStateOf<List<FootballMatch>>(emptyList()) }
    var standings by remember { mutableStateOf<List<StandingRow>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var retryTrigger by remember { mutableIntStateOf(0) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var myClubs by remember { mutableStateOf(ClubStore.loadClubs(context)) }
    var isPro by remember { mutableStateOf(TrialManager.hasProAccess(context)) }
    var lockedFeature by remember { mutableStateOf<String?>(null) }
    var bannerMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(initialSessionId) {
        FootballRepository.appContext = context.applicationContext
        TrialManager.init(context)
        isPro = TrialManager.hasProAccess(context)
        if (!initialSessionId.isNullOrBlank() && !TrialManager.isUnlocked(context)) {
            val (ok, msg) = TrialManager.verifySession(context, initialSessionId)
            isPro = TrialManager.hasProAccess(context)
            bannerMsg = msg
        }
    }

    fun requirePro(feature: String, action: () -> Unit) {
        if (TrialManager.hasProAccess(context)) action() else lockedFeature = feature
    }

    LaunchedEffect(selectedComp, selectedTab, isSearchOpen, retryTrigger) {
        isLoading = true
        errorMsg = null
        runCatching {
            matches = if (isSearchOpen || selectedTab == 3) FootballComp.entries.flatMap { runCatching { FootballRepository.fetchMatches(it) }.getOrElse { emptyList() } }.distinctBy { it.id }.sortedBy { it.utcDate } else FootballRepository.fetchMatches(selectedComp)
            standings = runCatching { FootballRepository.fetchStandings(selectedComp) }.getOrElse { emptyList() }
        }.onFailure {
            errorMsg = "Unable to load live fixtures. Check connection."
        }
        isLoading = false
    }
    LaunchedEffect(Unit) { FootballRepository.preloadOtherLeagues() }

    val today = remember { LocalDate.now() }
    val filteredMatches = remember(matches, selectedTab, myClubs, searchQuery, ukTvOnly) {
        val base = when (selectedTab) {
            0 -> matches.filter { it.status != "FINISHED" && !it.ukDate.isBefore(today.minusDays(1)) }
            1 -> matches.filter { it.status == "FINISHED" }.reversed()
            3 -> matches.filter { myClubs.contains(it.homeTeam) || myClubs.contains(it.awayTeam) }
            else -> matches
        }
        val tvFiltered = if (ukTvOnly) base.filter { !it.tvChannel.contains("Blackout", true) && !it.tvChannel.equals("UK TBA", true) } else base
        if (searchQuery.isBlank()) tvFiltered
        else tvFiltered.filter { it.homeTeam.contains(searchQuery, true) || it.awayTeam.contains(searchQuery, true) || it.tvChannel.contains(searchQuery, true) }
    }

    Scaffold(
        containerColor = Color(0xFF090D16),
        topBar = {
            Column(Modifier.background(Color(0xFF0F172A)).statusBarsPadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "KickoffBeacon",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color(0xFF10B981),
                            modifier = Modifier.combinedClickable(onClick = {}, onLongClick = { lockedFeature = "Owner Unlock" })
                        )
                        Spacer(Modifier.width(8.dp))
                        Surface(color = Color(0xFF1E293B), shape = RoundedCornerShape(6.dp)) {
                            Text("v${BuildConfig.VERSION_NAME} • UK TV", modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = Color(0xFF38BDF8))
                        }
                        if (isPro) {
                            Spacer(Modifier.width(6.dp))
                            Surface(color = Color(0xFF065F46), shape = RoundedCornerShape(6.dp)) {
                                Text("PRO", modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = Color(0xFF34D399))
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CheckUpdateIconButton()
                        IconButton(onClick = {
                            requirePro("My Clubs Matchday Alerts") {
                                if (clubAlertsEnabled) {
                                    ClubNotificationPrefs.setEnabled(context, false)
                                    clubAlertsEnabled = false
                                    banner = "On-device matchday alerts turned off."
                                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    ClubNotificationPrefs.setEnabled(context, true)
                                    clubAlertsEnabled = true
                                    banner = "On-device My Clubs matchday alerts enabled (zero data collected)."
                                }
                            }
                        }) {
                            Icon(
                                if (clubAlertsEnabled) Icons.Default.Notifications else Icons.Outlined.NotificationsNone,
                                contentDescription = "Matchday Alerts",
                                tint = if (clubAlertsEnabled) Color(0xFFFACC15) else Color.LightGray
                            )
                        }
                        IconButton(onClick = { isSearchOpen = !isSearchOpen; if (!isSearchOpen) searchQuery = "" }) {
                            Icon(if (isSearchOpen) Icons.Default.Close else Icons.Default.Search, contentDescription = "Search", tint = Color.White)
                        }
                    }
                }
                if (isSearchOpen) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search any club across all leagues or Sky / TNT...") },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear search", tint = Color.LightGray)
                                }
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        FilterChip(
                            selected = ukTvOnly,
                            onClick = { ukTvOnly = !ukTvOnly },
                            label = { Text("📺 On UK TV") }
                        )
                    }
                    items(FootballComp.entries) { comp ->
                        FilterChip(
                            selected = selectedComp == comp,
                            onClick = { selectedComp = comp },
                            label = { Text(comp.label) }
                        )
                    }
                }
            }
        },
        bottomBar = {
            NavigationBar(containerColor = Color(0xFF0F172A)) {
                val navItems = listOf(
                    Triple("Fixtures", Icons.Default.DateRange, 0),
                    Triple("Results", Icons.Default.CheckCircle, 1),
                    Triple("Table", Icons.Default.List, 2),
                    Triple("My Clubs", Icons.Default.Star, 3)
                )
                navItems.forEach { (label, icon, idx) ->
                    NavigationBarItem(
                        selected = selectedTab == idx,
                        onClick = {
                            if (idx == 3) requirePro("My Clubs Watchlist") { selectedTab = idx }
                            else selectedTab = idx
                        },
                        icon = { Icon(icon, contentDescription = label) },
                        label = { Text(label) }
                    )
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                isLoading -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color(0xFF10B981))
                errorMsg != null -> Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(errorMsg!!, color = Color.LightGray, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { retryTrigger++ }) { Text("Retry") }
                }
                selectedTab == 2 -> StandingsList(standings, myClubs) { club ->
                    requirePro("My Clubs Watchlist") { myClubs = ClubStore.toggleClub(context, club); ClubNotificationPrefs.triggerImmediateCheck(context) }
                }
                filteredMatches.isEmpty() -> Text(
                    if (selectedTab == 3) "Tap the star next to any club to follow their fixtures here." else "No matches found for this filter.",
                    Modifier.align(Alignment.Center).padding(24.dp),
                    color = Color.LightGray,
                    textAlign = TextAlign.Center
                )
                else -> {
                    val matchListState = androidx.compose.foundation.lazy.rememberLazyListState()
                    LaunchedEffect(selectedTab, selectedComp, filteredMatches.size, searchQuery) {
                        if (filteredMatches.isNotEmpty()) {
                            val idx = if (selectedTab == 0 || selectedTab == 3 || searchQuery.isNotBlank()) {
                                val found = filteredMatches.indexOfFirst { !it.ukDate.isBefore(today) }
                                if (found >= 0) found else (filteredMatches.size - 1)
                            } else 0
                            matchListState.scrollToItem(idx)
                        }
                    }
                    LazyColumn(
                        state = matchListState,
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                    items(filteredMatches, key = { it.id }) { match ->
                        MatchCard(
                            match = match,
                            isHomeFav = myClubs.contains(match.homeTeam),
                            isAwayFav = myClubs.contains(match.awayTeam),
                            onFavHome = { requirePro("My Clubs Watchlist") { myClubs = ClubStore.toggleClub(context, match.homeTeam) } },
                            onFavAway = { requirePro("My Clubs Watchlist") { myClubs = ClubStore.toggleClub(context, match.awayTeam) } },
                            onCalendar = { requirePro("Kickoff Calendar Alerts") { ClubStore.addKickoffReminder(context, match) } },
                            onHighlights = { requirePro("Match Highlights") { ClubStore.openHighlights(context, match) } },
                            onShare = { requirePro("Match Sharing") { ClubStore.shareMatch(context, match) } }
                        )
                    }
                }
                }
            }
        }
    }

    bannerMsg?.let { msg ->
        AlertDialog(
            onDismissRequest = { bannerMsg = null },
            title = { Text("KickoffBeacon Pro") },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { bannerMsg = null }) { Text("OK") } }
        )
    }
    banner?.let { msg -> AlertDialog(onDismissRequest = { banner = null }, title = { Text("KickoffBeacon") }, text = { Text(msg) }, confirmButton = { TextButton(onClick = { banner = null }) { Text("OK") } }) }
    lockedFeature?.let { feat ->
        ProUnlockDialog(featureName = feat, onUnlocked = { isPro = true }, onDismiss = { lockedFeature = null })
    }
}

@Composable
fun MatchCard(
    match: FootballMatch,
    isHomeFav: Boolean,
    isAwayFav: Boolean,
    onFavHome: () -> Unit,
    onFavAway: () -> Unit,
    onCalendar: () -> Unit,
    onHighlights: () -> Unit,
    onShare: () -> Unit
) {
    val dateFmt = remember { DateTimeFormatter.ofPattern("EEE d MMM") }
    val isLive = match.status == "IN_PLAY" || match.status == "PAUSED"
    val isFinished = match.status == "FINISHED"

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF111827)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("${match.ukDate.format(dateFmt)} • ${match.ukTimeLabel} UK", style = MaterialTheme.typography.labelMedium, color = Color(0xFF94A3B8))
                Surface(
                    color = if (isLive) Color(0xFFDC2626) else Color(0xFF1E293B),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = if (isLive) "LIVE" else match.tvChannel,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isLive) Color.White else Color(0xFF38BDF8)
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    AsyncImage(model = match.homeCrest, contentDescription = null, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(match.homeTeam, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    IconButton(onClick = onFavHome, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Star, contentDescription = "Star Home", tint = if (isHomeFav) Color(0xFFFACC15) else Color(0xFF475569), modifier = Modifier.size(18.dp))
                    }
                }

                Box(
                    modifier = Modifier.padding(horizontal = 10.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF1F2937)).padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = if (match.homeScore != null && match.awayScore != null) "${match.homeScore} - ${match.awayScore}" else "VS",
                        fontWeight = FontWeight.ExtraBold,
                        color = if (isLive) Color(0xFF10B981) else Color.White
                    )
                }

                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                    IconButton(onClick = onFavAway, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Star, contentDescription = "Star Away", tint = if (isAwayFav) Color(0xFFFACC15) else Color(0xFF475569), modifier = Modifier.size(18.dp))
                    }
                    Text(match.awayTeam, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    AsyncImage(model = match.awayCrest, contentDescription = null, modifier = Modifier.size(28.dp))
                }
            }

            if (match.tvChannel.contains("Blackout", true) && match.globalTvHint.isNotBlank()) {
                Text(
                    text = "🌍 ${match.globalTvHint}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF94A3B8)
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                if (!isFinished) {
                    TextButton(onClick = onCalendar, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Icon(Icons.Default.Notifications, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Remind", style = MaterialTheme.typography.labelSmall)
                    }
                } else {
                    TextButton(onClick = onHighlights, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Highlights", style = MaterialTheme.typography.labelSmall)
                    }
                }
                TextButton(onClick = onShare, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Share", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
fun StandingsList(rows: List<StandingRow>, myClubs: Set<String>, onToggleClub: (String) -> Unit) {
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                Text("#", Modifier.width(28.dp), color = Color.Gray, style = MaterialTheme.typography.labelSmall)
                Text("Club", Modifier.weight(1f), color = Color.Gray, style = MaterialTheme.typography.labelSmall)
                Text("P", Modifier.width(30.dp), color = Color.Gray, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
                Text("GD", Modifier.width(36.dp), color = Color.Gray, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
                Text("Pts", Modifier.width(36.dp), color = Color.Gray, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.End)
            }
        }
        items(rows) { r ->
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF111827)), shape = RoundedCornerShape(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onToggleClub(r.teamName) }.padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${r.position}", Modifier.width(28.dp), fontWeight = FontWeight.Bold, color = Color(0xFF10B981))
                    AsyncImage(model = r.crest, contentDescription = null, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(r.teamName, Modifier.weight(1f), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (myClubs.contains(r.teamName)) {
                        Icon(Icons.Default.Star, contentDescription = null, tint = Color(0xFFFACC15), modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("${r.played}", Modifier.width(30.dp), color = Color.LightGray, textAlign = TextAlign.Center)
                    Text("${r.gd}", Modifier.width(36.dp), color = Color.LightGray, textAlign = TextAlign.Center)
                    Text("${r.points}", Modifier.width(36.dp), fontWeight = FontWeight.ExtraBold, color = Color.White, textAlign = TextAlign.End)
                }
            }
        }
    }
}
