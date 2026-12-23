package com.example.candlealert

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.Context
import android.util.Xml
import android.content.pm.PackageManager
import android.Manifest
import android.media.RingtoneManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.io.StringReader
import java.time.LocalTime
import java.time.format.DateTimeFormatterBuilder
import org.xmlpull.v1.XmlPullParser
import kotlin.concurrent.thread

data class EconomicEvent(
    val id: String,
    val title: String,
    val country: String,
    val currency: String,
    val impact: String,
    val timeUtc: String,
    val category: String,
    val consensus: String,
    val previous: String,
    val actual: String,
    val url: String,
    val timeNote: String = ""
) {
    fun epochMillis(): Long? = runCatching { Instant.parse(timeUtc).toEpochMilli() }.getOrNull()
    fun displayTime(zone: ZoneId): String {
        val instant = runCatching { Instant.parse(timeUtc) }.getOrNull() ?: return "Time not available"
        val date = DateTimeFormatter.ofPattern("EEE, dd MMM", Locale.getDefault()).withZone(zone).format(instant)
        return if (timeNote.isNotBlank()) "$date • $timeNote" else "$date • " + DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault()).withZone(zone).format(instant)
    }
    fun alarmKey(): String = id
}

object EconomicCalendarRepository {
    private const val FEED_URL = "https://nfs.faireconomy.media/ff_calendar_thisweek.xml"
    private const val CACHE_NAME = "forex_factory_calendar_cache"
    private const val CACHE_XML = "weekly_xml"
    private const val CACHE_TIME = "fetched_at"
    // Forex Factory limits export downloads; refresh at most once per hour.
    private const val CACHE_TTL_MS = 60L * 60L * 1000L
    private val NEW_YORK = ZoneId.of("America/New_York")
    private val feedTimeFormatter = DateTimeFormatterBuilder()
        .parseCaseInsensitive()
        .appendPattern("h:mma")
        .toFormatter(Locale.US)

    fun load(
        context: Context,
        from: LocalDate,
        to: LocalDate,
        callback: (Result<List<EconomicEvent>>) -> Unit
    ) {
        thread(name = "economic-calendar") {
            val result = runCatching {
                require(!to.isBefore(from)) { "Invalid date range" }
                val cache = context.getSharedPreferences(CACHE_NAME, Context.MODE_PRIVATE)
                val cachedXml = cache.getString(CACHE_XML, null)
                val cachedAt = cache.getLong(CACHE_TIME, 0L)
                val cacheIsFresh = !cachedXml.isNullOrBlank() &&
                    System.currentTimeMillis() - cachedAt < CACHE_TTL_MS

                if (cacheIsFresh) {
                    parse(cachedXml!!)
                } else {
                    try {
                        val downloaded = downloadFeed()
                        val parsed = parse(downloaded) // Validate before replacing a good cache.
                        cache.edit()
                            .putString(CACHE_XML, downloaded)
                            .putLong(CACHE_TIME, System.currentTimeMillis())
                            .apply()
                        parsed
                    } catch (networkError: Exception) {
                        // A temporary outage or provider throttle should not blank the News tab.
                        if (!cachedXml.isNullOrBlank()) parse(cachedXml) else throw networkError
                    }
                }
            }
            callback(result)
        }
    }

    private fun downloadFeed(): String {
        val connection = (URL(FEED_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 20000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/xml, text/xml;q=0.9, */*;q=0.8")
            setRequestProperty("User-Agent", "CandleAlert-Android/1.5")
        }
        try {
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            check(status in 200..299) { "Calendar feed returned HTTP $status" }
            check(body.contains("<weeklyevents", ignoreCase = true)) {
                "Calendar provider did not return a valid weekly XML feed."
            }
            return body
        } finally {
            connection.disconnect()
        }
    }

    private fun parse(xml: String): List<EconomicEvent> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(StringReader(xml))
        val allowed = setOf("title", "country", "date", "time", "impact", "forecast", "previous", "actual")
        val parsed = mutableListOf<EconomicEvent>()
        var fields: MutableMap<String, String>? = null
        var rootSeen = false
        var eventType = parser.eventType

        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name.lowercase(Locale.US)
                    if (name == "weeklyevents") rootSeen = true
                    if (name == "event") {
                        fields = mutableMapOf()
                    } else if (fields != null && name in allowed) {
                        fields!![name] = parser.nextText().trim()
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name.equals("event", true)) {
                        fields?.let { buildEvent(it) }?.let(parsed::add)
                        fields = null
                    }
                }
            }
            eventType = parser.next()
        }

        check(rootSeen) { "Calendar provider returned an unsupported XML format." }
        return parsed.distinctBy { it.id }.sortedBy { it.epochMillis() ?: Long.MAX_VALUE }
    }

    private fun buildEvent(fields: Map<String, String>): EconomicEvent? {
        val title = fields["title"].orEmpty().trim()
        val dateRaw = fields["date"].orEmpty().trim()
        val timeRaw = fields["time"].orEmpty().trim()
        if (title.isBlank() || dateRaw.isBlank()) return null

        val date = runCatching {
            LocalDate.parse(dateRaw, DateTimeFormatter.ofPattern("MM-dd-uuuu", Locale.US))
        }.getOrNull() ?: return null

        val timeNote = when {
            timeRaw.equals("All Day", true) -> "All day"
            timeRaw.equals("Tentative", true) -> "Tentative"
            timeRaw.isBlank() -> "Time not set"
            else -> ""
        }
        val localTime = if (timeNote.isNotBlank()) {
            LocalTime.MIDNIGHT
        } else {
            runCatching { LocalTime.parse(timeRaw.replace(" ", ""), feedTimeFormatter) }.getOrNull()
                ?: return null
        }
        val timeUtc = date.atTime(localTime).atZone(NEW_YORK).toInstant().toString()

        val currency = fields["country"].orEmpty().trim().uppercase(Locale.US)
        val impactRaw = fields["impact"].orEmpty().trim().lowercase(Locale.US)
        val impact = when (impactRaw) {
            "high", "red" -> "high"
            "medium", "moderate", "orange" -> "medium"
            "low", "green" -> "low"
            else -> impactRaw.ifBlank { "unknown" }
        }
        val id = listOf(dateRaw, timeRaw, currency, title).joinToString("_")
        return EconomicEvent(
            id = id,
            title = title,
            country = "Global / not specified",
            currency = currency,
            impact = impact,
            timeUtc = timeUtc,
            category = "",
            consensus = fields["forecast"].orEmpty(),
            previous = fields["previous"].orEmpty(),
            actual = fields["actual"].orEmpty(),
            url = "https://www.forexfactory.com/calendar",
            timeNote = timeNote
        )
    }
}

object EconomicAlertScheduler {
    const val PREFS_KEY = "economic_alerts"
    const val CHANNEL_ID = "economic_calendar_alerts"
    const val MISSED_PREFS_KEY = "economic_alert_missed"

    fun ensureNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Economic calendar", NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "Reminders before scheduled economic releases"
                        setSound(
                            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
                        )
                        enableVibration(true)
                    }
                )
            }
        }
    }

    fun notificationsEnabled(context: Context): Boolean {
        ensureNotificationChannel(context)
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = manager.getNotificationChannel(CHANNEL_ID) ?: return false
            if (channel.importance < NotificationManager.IMPORTANCE_DEFAULT || channel.sound == null) return false
        }
        return true
    }

    fun preciseAlarmAllowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun schedule(context: Context, event: EconomicEvent, minutesBefore: Int): Boolean {
        val release = event.epochMillis() ?: return false
        val before = minutesBefore.coerceAtLeast(0)
        val triggerAt = release - before * 60_000L
        if (triggerAt <= System.currentTimeMillis() || !notificationsEnabled(context)) return false

        val key = event.id
        val saved = JSONObject().apply {
            put("id", event.id)
            put("title", event.title)
            put("country", event.country)
            put("currency", event.currency)
            put("impact", event.impact)
            put("timeUtc", event.timeUtc)
            put("minutesBefore", before)
        }.toString()
        val prefs = context.getSharedPreferences("prefs", 0)
        val previous = prefs.getStringSet(PREFS_KEY, emptySet())?.toMutableSet() ?: mutableSetOf()
        val updated = previous.toMutableSet().apply {
            removeAll { runCatching { JSONObject(it).optString("id") == key }.getOrDefault(false) }
            add(saved)
        }

        // Do not persist a reminder as active unless Android accepted the PendingIntent.
        if (!setAlarm(context, key, event.title, event.country, triggerAt, before)) return false
        if (!prefs.edit().putStringSet(PREFS_KEY, updated).commit()) {
            context.getSystemService(AlarmManager::class.java).cancel(pendingIntent(context, key, "", "", 0))
            return false
        }
        return true
    }

    fun cancel(context: Context, eventId: String) {
        val prefs = context.getSharedPreferences("prefs", 0)
        val alarms = prefs.getStringSet(PREFS_KEY, emptySet())?.toMutableSet() ?: mutableSetOf()
        alarms.removeAll { runCatching { JSONObject(it).optString("id") == eventId }.getOrDefault(false) }
        prefs.edit().putStringSet(PREFS_KEY, alarms).apply()
        context.getSystemService(AlarmManager::class.java).cancel(pendingIntent(context, eventId, "", "", 0))
    }

    fun hasAlarm(context: Context, eventId: String): Boolean {
        val alarms = context.getSharedPreferences("prefs", 0).getStringSet(PREFS_KEY, emptySet()) ?: emptySet()
        return alarms.any { runCatching { JSONObject(it).optString("id") == eventId }.getOrDefault(false) }
    }

    fun rescheduleAll(context: Context) {
        val prefs = context.getSharedPreferences("prefs", 0)
        val alarms = prefs.getStringSet(PREFS_KEY, emptySet())?.toMutableSet() ?: mutableSetOf()
        val keep = mutableSetOf<String>()
        alarms.forEach { raw ->
            runCatching {
                val o = JSONObject(raw)
                val id = o.optString("id")
                val title = o.optString("title")
                val country = o.optString("country")
                val time = Instant.parse(o.optString("timeUtc")).toEpochMilli()
                val before = o.optInt("minutesBefore").coerceAtLeast(0)
                val trigger = time - before * 60_000L
                if (id.isNotBlank() && trigger > System.currentTimeMillis()) {
                    // Keep future reminders recorded even if this reschedule attempt fails;
                    // a later app resume, reboot, or permission change can retry them.
                    keep.add(raw)
                    setAlarm(context, id, title, country, trigger, before)
                }
            }
        }
        prefs.edit().putStringSet(PREFS_KEY, keep).apply()
    }

    private fun setAlarm(context: Context, id: String, title: String, country: String, trigger: Long, before: Int): Boolean {
        return runCatching {
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            val pi = pendingIntent(context, id, title, country, before)
            if (Build.VERSION.SDK_INT >= 31 && !alarmManager.canScheduleExactAlarms()) {
                // Inexact alarms are a fallback, but the UI warns the user that Android
                // may delay them until precise-alarm access is enabled.
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
            } else {
                try {
                    alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
                } catch (_: SecurityException) {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
                }
            }
            true
        }.getOrDefault(false)
    }

    private fun pendingIntent(context: Context, id: String, title: String, country: String, before: Int): PendingIntent {
        val intent = Intent(context, EconomicAlertReceiver::class.java).apply {
            // PendingIntent identity includes data, avoiding rare hash-code collisions
            // between distinct event IDs that would otherwise replace one another.
            data = Uri.parse("candlealert://economic-alert/${Uri.encode(id)}")
            putExtra("event_id", id)
            putExtra("event_title", title)
            putExtra("event_country", country)
            putExtra("minutes_before", before)
        }
        return PendingIntent.getBroadcast(
            context,
            id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
class EconomicAlertReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val id = intent?.getStringExtra("event_id").orEmpty()
        val title = intent?.getStringExtra("event_title").orEmpty().ifBlank { "Economic release" }
        val country = intent?.getStringExtra("event_country").orEmpty()
        val before = intent?.getIntExtra("minutes_before", 0) ?: 0
        val manager = context.getSystemService(NotificationManager::class.java)

        EconomicAlertScheduler.ensureNotificationChannel(context)
        if (!EconomicAlertScheduler.notificationsEnabled(context)) {
            // Do not silently lose the user's reminder: report it the next time the app
            // opens and direct the user to notification settings.
            val missed = context.getSharedPreferences("prefs", 0)
                .getStringSet(EconomicAlertScheduler.MISSED_PREFS_KEY, emptySet())?.toMutableSet() ?: mutableSetOf()
            missed.add(JSONObject().apply {
                put("id", id)
                put("title", title)
                put("country", country)
                put("minutesBefore", before)
                put("occurredAt", System.currentTimeMillis())
            }.toString())
            context.getSharedPreferences("prefs", 0).edit()
                .putStringSet(EconomicAlertScheduler.MISSED_PREFS_KEY, missed).apply()
            removeStoredAlarm(context, id)
            return
        }

        val open = PendingIntent.getActivity(
            context, 8101, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val lead = if (before == 0) "Event is scheduled now" else "Event starts in $before min"
        val detail = listOf(country, lead).filter { it.isNotBlank() }.joinToString(" • ")
        val notification = NotificationCompat.Builder(context, EconomicAlertScheduler.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .build()

        manager.notify(id.hashCode(), notification)
        removeStoredAlarm(context, id)
    }

    private fun removeStoredAlarm(context: Context, id: String) {
        if (id.isBlank()) return
        val prefs = context.getSharedPreferences("prefs", 0)
        val alarms = prefs.getStringSet(EconomicAlertScheduler.PREFS_KEY, emptySet())?.toMutableSet() ?: mutableSetOf()
        alarms.removeAll { runCatching { JSONObject(it).optString("id") == id }.getOrDefault(false) }
        prefs.edit().putStringSet(EconomicAlertScheduler.PREFS_KEY, alarms).apply()
    }
}
