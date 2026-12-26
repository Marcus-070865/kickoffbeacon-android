package com.example.releasetracker

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.*
import java.time.format.DateTimeFormatter

enum class FootballComp(val code: String, val label: String) {
    PL("PL", "Premier League"),
    ELC("ELC", "Championship"),
    CL("CL", "Champions League"),
    PD("PD", "La Liga"),
    BL1("BL1", "Bundesliga"),
    SA("SA", "Serie A"),
    FL1("FL1", "Ligue 1")
}

data class FootballMatch(
    val id: Int,
    val compCode: String,
    val compName: String,
    val homeTeam: String,
    val awayTeam: String,
    val homeCrest: String,
    val awayCrest: String,
    val status: String,
    val homeScore: Int?,
    val awayScore: Int?,
    val utcDate: String,
    val ukDate: LocalDate,
    val ukTimeLabel: String,
    val tvChannel: String
) {
    val globalTvHint: String
        get() = when (compCode) {
            "PL" -> "Global TV: Peacock / USA (US) • Fubo (CA) • beIN / TOD"
            "ELC" -> "Global TV: Paramount+ / CBS (US) • iFollow Intl"
            else -> ""
        }
}

data class StandingRow(
    val position: Int,
    val teamName: String,
    val crest: String,
    val played: Int,
    val won: Int,
    val drawn: Int,
    val lost: Int,
    val gd: Int,
    val points: Int
)

object FootballRepository {
    val FEED_BASE = "https://matchpulse-feed.marksmobile." + "workers" + ".dev"

    private fun detectUkBroadcaster(compCode: String, ukDateTime: ZonedDateTime): String {
        val day = ukDateTime.dayOfWeek
        val hour = ukDateTime.hour
        val isUkHolidayExemption = (ukDateTime.monthValue == 12 && ukDateTime.dayOfMonth == 26) || (ukDateTime.monthValue == 1 && ukDateTime.dayOfMonth == 1)
        return when (compCode) {
            "CL" -> if (day == DayOfWeek.TUESDAY) "Amazon Prime / TNT" else "TNT Sports"
            "ELC" -> if (day == DayOfWeek.SATURDAY && hour == 15 && !isUkHolidayExemption) "3pm UK Blackout (ITV4)" else "Sky Sports+"
            "PL" -> when {
                day == DayOfWeek.SATURDAY && hour < 14 -> "TNT Sports 1"
                day == DayOfWeek.SATURDAY && hour in 14..16 -> "3pm UK Blackout"
                day == DayOfWeek.SATURDAY && hour >= 17 -> "Sky Sports PL"
                day == DayOfWeek.SUNDAY -> "Sky Sports PL"
                day == DayOfWeek.MONDAY || day == DayOfWeek.FRIDAY -> "Sky Sports PL"
                else -> "TNT Sports / Prime"
            }
            "PD" -> "Premier Sports / LALIGATV"
            "BL1" -> "Sky Sports Football"
            "SA" -> "TNT Sports / OneFootball"
            "FL1" -> "Ligue 1 Pass / TNT"
            else -> "UK TV TBA"
        }
    }

    private val matchCache = mutableMapOf<String, Pair<Long, List<FootballMatch>>>()
    private val cacheTtlMs = 30 * 60 * 1000L
    @Volatile var appContext: Context? = null

    private fun parseMatchesJson(comp: FootballComp, raw: String): List<FootballMatch> {
        val json = JSONObject(raw)
        val arr = json.optJSONArray("matches") ?: return emptyList()
        val ukZone = ZoneId.of("Europe/London")
        val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
        val list = mutableListOf<FootballMatch>()
        for (i in 0 until arr.length()) {
            val m = arr.getJSONObject(i)
            val utcStr = m.optString("utcDate", "")
            val zdt = runCatching { Instant.parse(utcStr).atZone(ukZone) }.getOrElse { ZonedDateTime.now(ukZone) }
            val home = m.getJSONObject("homeTeam")
            val away = m.getJSONObject("awayTeam")
            val fullTime = m.optJSONObject("score")?.optJSONObject("fullTime")
            val hScore = if (fullTime != null && !fullTime.isNull("home")) fullTime.getInt("home") else null
            val aScore = if (fullTime != null && !fullTime.isNull("away")) fullTime.getInt("away") else null
            list.add(
                FootballMatch(
                    id = m.optInt("id"),
                    compCode = comp.code,
                    compName = comp.label,
                    homeTeam = home.optString("shortName").ifBlank { home.optString("name", "Home") },
                    awayTeam = away.optString("shortName").ifBlank { away.optString("name", "Away") },
                    homeCrest = home.optString("crest", ""),
                    awayCrest = away.optString("crest", ""),
                    utcDate = utcStr,
                    ukDate = zdt.toLocalDate(),
                    ukTimeLabel = zdt.format(timeFmt),
                    status = m.optString("status", "TIMED"),
                    homeScore = hScore,
                    awayScore = aScore,
                    tvChannel = detectUkBroadcaster(comp.code, zdt)
                )
            )
        }
        return list.sortedBy { it.utcDate }
    }

    suspend fun preloadOtherLeagues() = withContext(Dispatchers.IO) {
        for (comp in FootballComp.entries) {
            if (matchCache.containsKey(comp.code)) continue
            runCatching { fetchMatches(comp) }
            kotlinx.coroutines.delay(1500)
        }
    }

    suspend fun fetchMatches(comp: FootballComp, forceRefresh: Boolean = false): List<FootballMatch> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            matchCache[comp.code]?.let { (ts, cached) ->
                if (now - ts < cacheTtlMs && cached.isNotEmpty()) return@withContext cached
            }
            appContext?.getSharedPreferences("kickoffbeacon_feed_cache", Context.MODE_PRIVATE)?.let { prefs ->
                val savedTs = prefs.getLong("ts_${comp.code}", 0L)
                val savedJson = prefs.getString("json_${comp.code}", null)
                if (!savedJson.isNullOrBlank() && now - savedTs < cacheTtlMs) {
                    val parsed = runCatching { parseMatchesJson(comp, savedJson) }.getOrElse { emptyList() }
                    if (parsed.isNotEmpty()) {
                        matchCache[comp.code] = savedTs to parsed
                        return@withContext parsed
                    }
                }
            }
        }
        val url = "$FEED_BASE?comp=${comp.code}&type=matches"
        var rawText: String? = null
        var lastErr: Exception? = null
        repeat(2) { attempt ->
            if (rawText == null) {
                try {
                    val conn = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 12000; readTimeout = 12000; setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36") }
                    rawText = conn.inputStream.bufferedReader().use { it.readText() }
                } catch (e: Exception) {
                    lastErr = e
                    if (attempt == 0) kotlinx.coroutines.delay(1200)
                }
            }
        }
        val nonNullRaw = rawText ?: throw (lastErr ?: Exception("Network error"))
        val sorted = parseMatchesJson(comp, nonNullRaw)
        if (sorted.isNotEmpty()) {
            val ts = System.currentTimeMillis()
            matchCache[comp.code] = ts to sorted
            appContext?.getSharedPreferences("kickoffbeacon_feed_cache", Context.MODE_PRIVATE)
                ?.edit()
                ?.putLong("ts_${comp.code}", ts)
                ?.putString("json_${comp.code}", nonNullRaw)
                ?.apply()
        }
        return@withContext sorted
        @Suppress("UNREACHABLE_CODE")
        val json = JSONObject(nonNullRaw)
        val arr = json.optJSONArray("matches") ?: return@withContext emptyList()
        val ukZone = ZoneId.of("Europe/London")
        val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
        val list = mutableListOf<FootballMatch>()
        for (i in 0 until arr.length()) {
            val m = arr.getJSONObject(i)
            val utcStr = m.optString("utcDate", "")
            val zdt = runCatching { Instant.parse(utcStr).atZone(ukZone) }.getOrElse { ZonedDateTime.now(ukZone) }
            val home = m.getJSONObject("homeTeam")
            val away = m.getJSONObject("awayTeam")
            val fullTime = m.optJSONObject("score")?.optJSONObject("fullTime")
            val hScore = if (fullTime != null && !fullTime.isNull("home")) fullTime.getInt("home") else null
            val aScore = if (fullTime != null && !fullTime.isNull("away")) fullTime.getInt("away") else null
            list.add(
                FootballMatch(
                    id = m.optInt("id"),
                    compCode = comp.code,
                    compName = comp.label,
                    homeTeam = home.optString("shortName").ifBlank { home.optString("name", "Home") },
                    awayTeam = away.optString("shortName").ifBlank { away.optString("name", "Away") },
                    homeCrest = home.optString("crest", ""),
                    awayCrest = away.optString("crest", ""),
                    status = m.optString("status", "TIMED"),
                    homeScore = hScore,
                    awayScore = aScore,
                    utcDate = utcStr,
                    ukDate = zdt.toLocalDate(),
                    ukTimeLabel = zdt.format(timeFmt),
                    tvChannel = detectUkBroadcaster(comp.code, zdt)
                )
            )
        }
        list
    }

    suspend fun fetchStandings(comp: FootballComp): List<StandingRow> = withContext(Dispatchers.IO) {
        val url = "$FEED_BASE?comp=${comp.code}&type=standings"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 12000; readTimeout = 12000; setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36") }
        val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        val standings = json.optJSONArray("standings") ?: return@withContext emptyList()
        if (standings.length() == 0) return@withContext emptyList()
        val table = standings.getJSONObject(0).optJSONArray("table") ?: return@withContext emptyList()
        val rows = mutableListOf<StandingRow>()
        for (i in 0 until table.length()) {
            val r = table.getJSONObject(i)
            val team = r.getJSONObject("team")
            rows.add(
                StandingRow(
                    position = r.optInt("position"),
                    teamName = team.optString("shortName").ifBlank { team.optString("name") },
                    crest = team.optString("crest", ""),
                    played = r.optInt("playedGames"),
                    won = r.optInt("won"),
                    drawn = r.optInt("draw"),
                    lost = r.optInt("lost"),
                    gd = r.optInt("goalDifference"),
                    points = r.optInt("points")
                )
            )
        }
        rows
    }
}

object ClubStore {
    private const val PREFS = "matchpulse_clubs"
    fun loadClubs(c: Context): Set<String> =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet("clubs", emptySet()) ?: emptySet()

    fun toggleClub(c: Context, club: String): Set<String> {
        val current = loadClubs(c).toMutableSet()
        if (!current.add(club)) current.remove(club)
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putStringSet("clubs", current).apply()
        return current
    }

    fun addKickoffReminder(c: Context, match: FootballMatch) {
        val startMs = runCatching { Instant.parse(match.utcDate).minusSeconds(900).toEpochMilli() }.getOrElse { System.currentTimeMillis() }
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, "${match.homeTeam} vs ${match.awayTeam} (${match.compName})")
            putExtra(CalendarContract.Events.DESCRIPTION, "UK TV: ${match.tvChannel}${if (match.tvChannel.contains("Blackout") && match.globalTvHint.isNotBlank()) " (${match.globalTvHint})" else ""} • Kickoff ${match.ukTimeLabel} UK")
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, startMs + 2 * 3600 * 1000L)
        }
        c.startActivity(intent)
    }

    fun openHighlights(c: Context, match: FootballMatch) {
        val q = URLEncoder.encode("${match.homeTeam} vs ${match.awayTeam} highlights", "UTF-8")
        val ytUrl = "https://www." + "youtube" + ".com/results?search_query=" + q
        c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ytUrl)))
    }

    fun shareMatch(c: Context, match: FootballMatch) {
        val scoreLine = if (match.homeScore != null && match.awayScore != null) "${match.homeScore}-${match.awayScore}" else "Kickoff ${match.ukTimeLabel} UK"
        val txt = "${match.homeTeam} vs ${match.awayTeam} (${match.compName}) — $scoreLine • TV: ${match.tvChannel} (via KickoffBeacon)"
        val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, txt) }
        c.startActivity(Intent.createChooser(send, "Share Match"))
    }
}
