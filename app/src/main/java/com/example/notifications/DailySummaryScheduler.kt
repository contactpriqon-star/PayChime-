package com.example.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.SettingsAndQueueStore
import com.example.data.local.LocalTransactionEntity
import com.example.data.local.PayChimeDatabase
import com.example.tax.formatInr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class DailySummaryReport(
    val dateLabel: String,
    val totalRevenuePaise: Long,
    val transactionCount: Int,
    val averageTicketPaise: Long,
    val topOutletName: String?,
    val topOutletRevenuePaise: Long,
    val topUpiApp: String?,
    val pendingOfflineCount: Int,
    val outletBreakdownLines: List<String>,
)

object DailySummaryAggregator {

    suspend fun aggregateToday(context: Context): DailySummaryReport = withContext(Dispatchers.IO) {
        val calStart = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startMs = calStart.timeInMillis
        val endMs = startMs + 86_400_000L - 1L

        val dao = PayChimeDatabase.getInstance(context.applicationContext).localTransactionDao()
        val todayTxns = dao.getTransactionsInRangeSnapshot(startMs, endMs)
        val pendingCount = todayTxns.count { it.syncStatus != LocalTransactionEntity.SYNC_STATUS_SYNCED }

        val totalPaise = todayTxns.sumOf { it.amountPaise }
        val count = todayTxns.size
        val avgPaise = if (count > 0) totalPaise / count else 0L

        val byOutlet = todayTxns
            .groupBy { it.outletName.ifBlank { "Main Counter" } }
            .mapValues { (_, list) -> list.sumOf { it.amountPaise } to list.size }
            .entries
            .sortedByDescending { it.value.first }

        val topOutlet = byOutlet.firstOrNull()
        val outletLines = byOutlet.take(4).map { (name, pair) ->
            "• $name: ${formatInr(pair.first, includeDecimals = false)} (${pair.second})"
        }

        val topApp = todayTxns
            .groupBy { it.upiApp.ifBlank { "UPI" } }
            .maxByOrNull { (_, list) -> list.sumOf { it.amountPaise } }
            ?.key

        val dateLabel = SimpleDateFormat("dd MMM yyyy", Locale.US).format(Date())

        DailySummaryReport(
            dateLabel = dateLabel,
            totalRevenuePaise = totalPaise,
            transactionCount = count,
            averageTicketPaise = avgPaise,
            topOutletName = topOutlet?.key,
            topOutletRevenuePaise = topOutlet?.value?.first ?: 0L,
            topUpiApp = topApp,
            pendingOfflineCount = pendingCount,
            outletBreakdownLines = outletLines,
        )
    }
}

object DailySummaryNotificationHelper {
    const val CHANNEL_ID = "paychime_daily_summary"
    private const val NOTIFICATION_ID = 4102

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Daily Revenue Summary",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Scheduled end-of-day UPI transaction totals and multi-outlet summary alerts."
            }
            manager.createNotificationChannel(channel)
        }
    }

    fun showDailySummaryNotification(
        context: Context,
        report: DailySummaryReport,
    ): Boolean {
        if (!hasNotificationPermission(context)) {
            return false
        }
        ensureChannel(context)

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = "Daily UPI Summary • ${formatInr(report.totalRevenuePaise, includeDecimals = false)}"
        val shortSummary = if (report.transactionCount == 0) {
            "No UPI payments logged today (${report.dateLabel})."
        } else {
            "${report.transactionCount} payment(s) • Avg ${formatInr(report.averageTicketPaise, includeDecimals = false)}" +
                (report.topOutletName?.let { " • Top: $it" } ?: "")
        }

        val expandedBody = buildString {
            appendLine(shortSummary)
            if (report.outletBreakdownLines.isNotEmpty()) {
                appendLine()
                appendLine("Store Breakdown:")
                report.outletBreakdownLines.forEach { appendLine(it) }
            }
            if (!report.topUpiApp.isNullOrBlank()) {
                appendLine("Top UPI App: ${report.topUpiApp}")
            }
            if (report.pendingOfflineCount > 0) {
                append("${report.pendingOfflineCount} payment(s) queued offline in Room DB.")
            }
        }.trim()

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_paychime)
            .setContentTitle(title)
            .setContentText(shortSummary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedBody))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        return try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing POST_NOTIFICATIONS permission: ${e.message}")
            false
        }
    }

    private const val TAG = "DailySummaryNotif"
}

/**
 * Play-policy-compliant JobScheduler background task that aggregates daily UPI transactions
 * from Room SQLite, posts a daily summary push notification, and schedules the next day's run.
 */
class DailySummaryJobService : JobService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        activeJob?.cancel()
        activeJob = serviceScope.launch {
            try {
                val settings = SettingsAndQueueStore(applicationContext).getCurrentSettings()
                if (settings.dailySummaryEnabled) {
                    val report = DailySummaryAggregator.aggregateToday(applicationContext)
                    DailySummaryNotificationHelper.showDailySummaryNotification(applicationContext, report)
                    // Schedule the next day's summary at the merchant's chosen time
                    DailySummaryScheduler.scheduleNextDailySummary(
                        context = applicationContext,
                        hourOfDay = settings.dailySummaryHour,
                        minute = settings.dailySummaryMinute,
                        forceTomorrow = true,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Daily summary background job error: ${e.message}")
            } finally {
                if (isActive) {
                    jobFinished(params, false)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        activeJob?.cancel()
        return true
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    companion object {
        private const val TAG = "DailySummaryJob"
    }
}

object DailySummaryScheduler {
    const val JOB_ID_DAILY_SUMMARY = 7301
    private const val WINDOW_SLACK_MS = 15L * 60L * 1000L // 15-minute OS batching window

    fun scheduleNextDailySummary(
        context: Context,
        hourOfDay: Int,
        minute: Int,
        forceTomorrow: Boolean = false,
    ): Boolean {
        val jobScheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            ?: return false

        val now = Calendar.getInstance()
        val target = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hourOfDay.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (forceTomorrow || !after(now)) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }

        val delayMs = (target.timeInMillis - now.timeInMillis).coerceAtLeast(60_000L)
        val component = ComponentName(context, DailySummaryJobService::class.java)
        val jobInfo = JobInfo.Builder(JOB_ID_DAILY_SUMMARY, component)
            .setMinimumLatency(delayMs)
            .setOverrideDeadline(delayMs + WINDOW_SLACK_MS)
            .setPersisted(true)
            .build()

        return try {
            val result = jobScheduler.schedule(jobInfo)
            result == JobScheduler.RESULT_SUCCESS
        } catch (e: Exception) {
            Log.w("DailySummaryScheduler", "Unable to schedule daily summary job: ${e.message}")
            false
        }
    }

    fun cancelDailySummary(context: Context) {
        val jobScheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            ?: return
        jobScheduler.cancel(JOB_ID_DAILY_SUMMARY)
    }

    fun isScheduled(context: Context): Boolean {
        val jobScheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
            ?: return false
        return jobScheduler.getPendingJob(JOB_ID_DAILY_SUMMARY) != null
    }

    suspend fun runDailySummaryNow(context: Context): Result<Pair<DailySummaryReport, Boolean>> {
        return try {
            val report = DailySummaryAggregator.aggregateToday(context)
            val posted = DailySummaryNotificationHelper.showDailySummaryNotification(context, report)
            Result.success(report to posted)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun formatScheduleTime(hourOfDay: Int, minute: Int): String {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hourOfDay.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
        }
        return SimpleDateFormat("h:mm a", Locale.US).format(cal.time)
    }
}
