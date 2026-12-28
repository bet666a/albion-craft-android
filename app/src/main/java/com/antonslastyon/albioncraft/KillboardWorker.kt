package com.antonslastyon.albioncraft

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class KillboardWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("albion_killboard", Context.MODE_PRIVATE)
        val playerId = prefs.getString("player_id", null) ?: return Result.success()
        val playerName = prefs.getString("player_name", "Персонаж") ?: "Персонаж"
        val server = prefs.getString("server", "europe") ?: "europe"
        if (!prefs.getBoolean("notifications_enabled", false)) return Result.success()
        val host = when (server) {
            "west" -> "https://gameinfo.albiononline.com/api/gameinfo"
            "east" -> "https://gameinfo-sgp.albiononline.com/api/gameinfo"
            else -> "https://gameinfo-ams.albiononline.com/api/gameinfo"
        }
        return try {
            val kills = fetchArray("$host/players/$playerId/kills")
            val deaths = fetchArray("$host/players/$playerId/deaths")
            val latestKill = eventId(kills.optJSONObject(0))
            val latestDeath = eventId(deaths.optJSONObject(0))
            if (!prefs.getBoolean("baseline_initialized", false)) {
                prefs.edit().putString("last_kill", latestKill).putString("last_death", latestDeath)
                    .putBoolean("baseline_initialized", true).apply()
                return Result.success()
            }
            val newKills = collectNew(kills, prefs.getString("last_kill", "") ?: "")
            val newDeaths = collectNew(deaths, prefs.getString("last_death", "") ?: "")
            prefs.edit().putString("last_kill", latestKill).putString("last_death", latestDeath).apply()
            var expensive = 0
            newKills.forEach { id ->
                val event = try { fetchObject("$host/events/$id") } catch (_: Exception) { null }
                if (event != null) {
                    val report = buildExpensiveReport(event, id, server)
                    if (report != null && report.optLong("value") > THRESHOLD) {
                        saveReport(prefs, report)
                        expensive++
                    }
                }
            }
            if (expensive > 0) showExpensiveNotification(playerName, expensive)
            if (newKills.isNotEmpty() || newDeaths.isNotEmpty()) showNotification(playerName, newKills.size, newDeaths.size)
            Result.success()
        } catch (_: Exception) { Result.retry() }
    }

    private fun fetchText(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 20000
        c.setRequestProperty("Accept", "application/json")
        c.setRequestProperty("User-Agent", "AlbionCraftAndroid/1.4")
        return try {
            if (c.responseCode !in 200..299) throw IllegalStateException("HTTP ${c.responseCode}")
            c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }
    private fun fetchArray(url: String) = JSONArray(fetchText(url))
    private fun fetchObject(url: String) = JSONObject(fetchText(url))
    private fun eventId(o: JSONObject?): String = if (o == null) "" else o.optString("EventId", o.optString("id", ""))

    private fun collectNew(items: JSONArray, lastId: String): List<String> {
        val result = mutableListOf<String>()
        for (i in 0 until minOf(items.length(), 40)) {
            val id = eventId(items.optJSONObject(i))
            if (id.isBlank() || id == lastId) break
            result.add(id)
        }
        return result
    }

    private fun buildExpensiveReport(event: JSONObject, id: String, server: String): JSONObject? {
        val victim = event.optJSONObject("Victim") ?: return null
        val equipment = victim.optJSONObject("Equipment") ?: JSONObject()
        val inventory = victim.optJSONArray("Inventory") ?: JSONArray()
        val items = mutableListOf<JSONObject>()
        val keys = equipment.keys()
        while (keys.hasNext()) {
            val slot = keys.next()
            val item = equipment.optJSONObject(slot) ?: continue
            val type = item.optString("Type", item.optString("type", ""))
            if (type.isNotBlank()) items.add(JSONObject().put("id", type).put("count", item.optInt("Count", 1).coerceAtLeast(1)).put("quality", item.optInt("Quality", 1)))
        }
        for (i in 0 until inventory.length()) {
            val item = inventory.optJSONObject(i) ?: continue
            val type = item.optString("Type", item.optString("type", ""))
            if (type.isNotBlank()) items.add(JSONObject().put("id", type).put("count", item.optInt("Count", 1).coerceAtLeast(1)).put("quality", item.optInt("Quality", 1)))
        }
        if (items.isEmpty()) return null
        val ids = items.map { it.optString("id") }.distinct()
        val marketHost = when (server) {
            "west" -> "west.albion-online-data.com"
            "east" -> "east.albion-online-data.com"
            else -> "europe.albion-online-data.com"
        }
        val prices = mutableMapOf<String, Long>()
        ids.chunked(60).forEach { chunk ->
            try {
                val encoded = chunk.joinToString(",") { java.net.URLEncoder.encode(it, "UTF-8") }
                val url = "https://$marketHost/api/v2/stats/prices/$encoded.json?locations=Caerleon,Bridgewatch,Fort%20Sterling,Lymhurst,Martlock,Thetford,Brecilien&qualities=1,2,3,4,5"
                val rows = JSONArray(fetchText(url))
                for (i in 0 until rows.length()) {
                    val row = rows.optJSONObject(i) ?: continue
                    val itemId = row.optString("item_id")
                    val price = listOf(row.optLong("sell_price_min"), row.optLong("buy_price_max")).filter { it > 0 }.minOrNull() ?: 0L
                    if (itemId.isNotBlank() && price > 0 && price < (prices[itemId] ?: Long.MAX_VALUE)) prices[itemId] = price
                }
            } catch (_: Exception) { }
        }
        var total = 0L
        val reportItems = JSONArray()
        items.forEach { item ->
            val unit = prices[item.optString("id")] ?: 0L
            val value = unit * item.optInt("count", 1)
            total += value
            reportItems.put(item.put("value", value))
        }
        if (total <= THRESHOLD) return null
        return JSONObject()
            .put("eventId", id)
            .put("date", event.optString("TimeStamp", event.optString("Timestamp", "")))
            .put("victim", victim.optString("Name", "Неизвестная жертва"))
            .put("killer", event.optJSONObject("Killer")?.optString("Name", "") ?: "")
            .put("fame", event.optLong("TotalVictimKillFame"))
            .put("value", total)
            .put("items", reportItems)
    }

    private fun saveReport(prefs: android.content.SharedPreferences, report: JSONObject) {
        val current = try { JSONArray(prefs.getString("expensive_reports", "[]")) } catch (_: Exception) { JSONArray() }
        val id = report.optString("eventId")
        for (i in 0 until current.length()) if (current.optJSONObject(i)?.optString("eventId") == id) return
        val next = JSONArray().put(report)
        for (i in 0 until minOf(current.length(), 99)) next.put(current.getJSONObject(i))
        prefs.edit().putString("expensive_reports", next.toString()).apply()
    }

    private fun showExpensiveNotification(name: String, count: Int) {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = "albion_expensive_kills"
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(channel, "Дорогие убийства", NotificationManager.IMPORTANCE_HIGH))
        val text = "Найдено дорогих убийств: $count. Потери жертв оценены выше 10 млн серебра."
        manager.notify(4103, NotificationCompat.Builder(applicationContext, channel)
            .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("💎 Albion Online · $name")
            .setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).build())
    }

    private fun showNotification(name: String, kills: Int, deaths: Int) {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = "albion_pvp_events"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) manager.createNotificationChannel(NotificationChannel(channel, "Albion PvP", NotificationManager.IMPORTANCE_DEFAULT))
        val parts = mutableListOf<String>()
        if (kills > 0) parts.add("Убийств: $kills")
        if (deaths > 0) parts.add("Смертей: $deaths")
        manager.notify(4102, NotificationCompat.Builder(applicationContext, channel)
            .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("Albion Online · $name")
            .setContentText(parts.joinToString(" · ")).setAutoCancel(true).build())
    }
    companion object { private const val THRESHOLD = 10_000_000L }
}
