package com.antonslastyon.albioncraft

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

class KillboardWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("albion_killboard", Context.MODE_PRIVATE)
        val playerId = prefs.getString("player_id", null) ?: return Result.success()
        val playerName = prefs.getString("player_name", "Персонаж") ?: "Персонаж"
        val server = prefs.getString("server", "europe") ?: "europe"
        val enabled = prefs.getBoolean("notifications_enabled", false)
        if (!enabled) return Result.success()

        val host = when (server) {
            "west" -> "https://gameinfo.albiononline.com/api/gameinfo"
            "east" -> "https://gameinfo-sgp.albiononline.com/api/gameinfo"
            else -> "https://gameinfo-ams.albiononline.com/api/gameinfo"
        }
        return try {
            val kills = fetch("$host/players/$playerId/kills")
            val deaths = fetch("$host/players/$playerId/deaths")
            val initialized = prefs.getBoolean("baseline_initialized", false)
            val latestKill = kills.optJSONObject(0)?.optString("EventId", "") ?: ""
            val latestDeath = deaths.optJSONObject(0)?.optString("EventId", "") ?: ""
            if (!initialized) {
                prefs.edit().putString("last_kill", latestKill).putString("last_death", latestDeath)
                    .putBoolean("baseline_initialized", true).apply()
                return Result.success()
            }

            val oldKill = prefs.getString("last_kill", "") ?: ""
            val oldDeath = prefs.getString("last_death", "") ?: ""
            val newKills = collectNew(kills, oldKill)
            val newDeaths = collectNew(deaths, oldDeath)
            prefs.edit().putString("last_kill", latestKill).putString("last_death", latestDeath).apply()
            if (newKills.isNotEmpty() || newDeaths.isNotEmpty()) {
                showNotification(playerName, newKills.size, newDeaths.size)
            }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    private fun fetch(url: String): JSONArray {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 12000
        connection.readTimeout = 12000
        connection.setRequestProperty("User-Agent", "AlbionCraftAndroid/1.2")
        return try {
            if (connection.responseCode !in 200..299) throw IllegalStateException("HTTP ${connection.responseCode}")
            JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }

    private fun collectNew(items: JSONArray, lastId: String): List<String> {
        val result = mutableListOf<String>()
        for (i in 0 until minOf(items.length(), 30)) {
            val id = items.optJSONObject(i)?.optString("EventId", "") ?: ""
            if (id.isBlank() || id == lastId) break
            result.add(id)
        }
        return result
    }

    private fun showNotification(name: String, kills: Int, deaths: Int) {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "albion_pvp_events"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(channelId, "Albion PvP", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val parts = mutableListOf<String>()
        if (kills > 0) parts.add("Убийств: $kills")
        if (deaths > 0) parts.add("Смертей: $deaths")
        val notification = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Albion Online · $name")
            .setContentText(parts.joinToString(" · "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(parts.joinToString(" · ")))
            .setAutoCancel(true)
            .build()
        manager.notify(4102, notification)
    }
}