package com.example.releasetracker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import java.time.LocalDate
import java.util.concurrent.TimeUnit

object ClubNotificationPrefs {
    private const val PREFS = "kickoffbeacon_notify_prefs"
    private const val KEY_ENABLED = "club_alerts_enabled"
    private const val KEY_NOTIFIED_IDS = "notified_match_ids"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) scheduleDailyCheck(context) else WorkManager.getInstance(context).cancelUniqueWork("kickoffbeacon_club_alerts")
    }

    fun hasNotified(context: Context, tag: String): Boolean {
        val set = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY_NOTIFIED_IDS, emptySet()) ?: emptySet()
        return tag in set
    }

    fun markNotified(context: Context, tag: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val set = (prefs.getStringSet(KEY_NOTIFIED_IDS, emptySet()) ?: emptySet()).toMutableSet()
        set.add(tag)
        prefs.edit().putStringSet(KEY_NOTIFIED_IDS, set).apply()
    }

    fun scheduleDailyCheck(context: Context) {
        val req = PeriodicWorkRequestBuilder<ClubMatchdayWorker>(6, TimeUnit.HOURS)
            .setInitialDelay(15, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "kickoffbeacon_club_alerts",
            ExistingPeriodicWorkPolicy.KEEP,
            req
        )
    }

    fun triggerImmediateCheck(context: Context) {
        if (!isEnabled(context)) return
        WorkManager.getInstance(context).enqueue(OneTimeWorkRequestBuilder<ClubMatchdayWorker>().build())
    }
}

class ClubMatchdayWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        if (!ClubNotificationPrefs.isEnabled(applicationContext)) return Result.success()
        if (!TrialManager.isUnlocked(applicationContext) && TrialManager.daysLeft(applicationContext) <= 0) return Result.success()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return Result.success()

        val clubs = ClubStore.loadClubs(applicationContext)
        if (clubs.isEmpty()) return Result.success()

        ensureChannel()
        val today = LocalDate.now()
        for (comp in FootballComp.entries) {
            val matches = runCatching { FootballRepository.fetchMatches(comp) }.getOrElse { emptyList() }
            for (m in matches) {
                if (m.ukDate == today && m.status != "FINISHED" && (clubs.contains(m.homeTeam) || clubs.contains(m.awayTeam))) {
                    val tag = "match_${m.id}_$today"
                    if (!ClubNotificationPrefs.hasNotified(applicationContext, tag)) {
                        fireNotification(
                            m.id,
                            "⚽ Matchday: ${m.homeTeam} vs ${m.awayTeam}",
                            "${m.ukTimeLabel} UK • ${m.tvChannel} (${m.compName})"
                        )
                        ClubNotificationPrefs.markNotified(applicationContext, tag)
                    }
                }
            }
        }
        return Result.success()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                "kickoffbeacon_matchday",
                "My Clubs Matchday Alerts",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "On-device matchday kickoff and UK TV channel notifications for starred clubs"
            }
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
    }

    private fun fireNotification(id: Int, title: String, text: String) {
        val intent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            applicationContext,
            id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(applicationContext, "kickoffbeacon_matchday")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(applicationContext).notify(id, notif)
    }
}
