package com.github.kr328.clash

import android.content.Context
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.LruCache
import com.github.kr328.clash.common.constants.Authorities
import com.github.kr328.clash.design.ObservedConnection
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.RequestScreen
import com.github.kr328.clash.design.RequestsDesign
import com.github.kr328.clash.service.StatusProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import org.json.JSONObject

class RequestsActivity : BaseActivity<RequestsDesign>() {
    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun main() {
        val page = RequestsDesign(this)
        setContentDesign(page)
        val feed = RequestFeed(this)
        var ticking = false
        suspend fun refresh(action: String = "read") {
            if (!activityStarted) return
            val state = withContext(Dispatchers.IO) { feed.read(action) }
            if (!activityStarted) return
            page.show(state)
            ticking = !state.frozen && state.error != R.string.requests_offline
        }
        try {
            while (isActive) {
                select<Unit> {
                    events.onReceive {
                        when (it) {
                            Event.ActivityStop -> {
                                ticking = false
                                page.dismiss()
                                withContext(Dispatchers.IO) { feed.leave() }
                            }
                            Event.ActivityStart, Event.ClashStart, Event.ClashStop,
                            Event.ServiceRecreated, Event.ProfileLoaded -> refresh()
                            else -> Unit
                        }
                    }
                    page.requests.onReceive {
                        refresh(when (it) {
                            RequestsDesign.Action.Record -> "record"
                            RequestsDesign.Action.Stop -> "stop"
                            RequestsDesign.Action.Clear -> "clear"
                        })
                    }
                    if (activityStarted && ticking) onTimeout(1000) { refresh() }
                }
            }
        } finally {
            page.dismiss()
            withContext(NonCancellable + Dispatchers.IO) { feed.leave() }
        }
    }
}

/** A single serialized reader. Only ask Android about a specific observed UID or process. */
internal class RequestFeed(
    context: Context,
    private val call: (String, Bundle) -> Bundle? = { action, input ->
        context.contentResolver.call(
            Uri.Builder().scheme("content").authority(Authorities.STATUS_PROVIDER).build(),
            StatusProvider.METHOD_REQUESTS, action, input,
        )
    },
) {
    private val pm = context.packageManager
    private data class AppKey(val uid: Int, val process: String)
    private data class App(
        val process: String, val label: String, val icon: Drawable.ConstantState?,
        val expires: Long = Long.MAX_VALUE,
    )
    private val apps = LruCache<AppKey, App>(64)
    private var session = ""
    private var cursor = 0L
    private val history = ArrayDeque<ObservedConnection>()
    // The reader is serialized. Published lists are immutable snapshots, including while a
    // previous diff is still running. Rebuild only on a cursor change or session reset.
    private var orderedHistory: List<ObservedConnection>? = null

    private fun app(uid: Int, process: String, now: Long): App {
        if (uid <= 0 && process.isEmpty()) return EMPTY_APP
        val key = AppKey(uid, process)
        apps.get(key)?.takeIf { it.expires > now }?.let { return it }
        val found = runCatching {
            // The core may report a package, package:service or a shared UID
            // alias. Never pick an arbitrary member of a shared UID.
            val processPackage = process.substringBefore(':').takeIf { it.isNotBlank() }
            val packages = if (uid <= 0) emptyList() else
                runCatching { pm.getPackagesForUid(uid) }.getOrNull()?.distinct().orEmpty()
            val pkg = when {
                packages.size == 1 -> packages.single()
                processPackage == null -> null
                packages.isEmpty() -> processPackage
                processPackage !in packages -> null
                else -> processPackage
            } ?: return@runCatching null
            if (packages.size != 1 && pm.getPackageInfo(pkg, 0).sharedUserId == pkg) return@runCatching null
            val info = pm.getApplicationInfo(pkg, 0)
            if (uid > 0 && info.uid != uid) return@runCatching null
            // OEM resource failures should not discard a confirmed package.
            val label = runCatching { info.loadLabel(pm).toString().take(96) }.getOrNull()
            val icon = runCatching { info.loadIcon(pm)?.constantState }.getOrNull()
            App(process.ifEmpty { pkg }, label?.takeIf { it.isNotBlank() } ?: pkg, icon)
        }.getOrNull() ?: App(process, "", null, now + 10_000L)
        apps.put(key, found)
        return found
    }

    private fun parse(raw: String, now: Long): ObservedConnection {
        val row = JSONObject(raw)
        val uid = row.optInt("uid")
        val app = app(uid, row.optString("process"), now)
        val path = row.optJSONArray("path")
        val net = when (val rawNet = row.getString("net")) {
            "tcp", "TCP" -> "TCP"
            "udp", "UDP" -> "UDP"
            else -> rawNet.uppercase(java.util.Locale.ROOT)
        }
        return ObservedConnection(
            row.getString("id"), row.getLong("start"), row.getLong("seen"),
            row.optString("host"), row.optString("ip"), row.optInt("port"),
            net, app.process, uid, app.label, app.icon,
            row.optString("rule"), row.optString("payload"),
            if (path == null) emptyList() else List(path.length()) { path.getString(it) },
            when (row.optString("route")) {
                "direct" -> ObservedConnection.Route.DIRECT
                "proxy" -> ObservedConnection.Route.PROXY
                else -> ObservedConnection.Route.UNKNOWN
            },
            row.getLong("up"), row.getLong("down"),
            if (row.has("upRate")) row.getLong("upRate") else null,
            if (row.has("downRate")) row.getLong("downRate") else null,
        )
    }

    private fun query(action: String) = call(action, Bundle().apply {
        putString("session", session)
        putLong("cursor", cursor)
    })

    private fun reset(next: String = "") {
        session = next
        cursor = 0
        history.clear()
        orderedHistory = null
        apps.evictAll()
    }

    fun leave() {
        if (session.isNotEmpty()) runCatching { query("leave") }
        reset()
    }

    fun read(action: String): RequestScreen {
        try {
            val first = query(action) ?: run {
                reset()
                return RequestScreen(error = R.string.requests_offline)
            }
            val now = SystemClock.elapsedRealtime()
            val token = requireNotNull(first.getString("session"))
            if (session != token) reset(token)
            val live = first.getStringArrayList("live").orEmpty().map { parse(it, now) }
            var page = first
            // Bound the number of catch-up IPC calls even on an invalid page sequence.
            var chunks = 0
            while (true) {
                require(page.getString("session") == session)
                val rows = page.getStringArrayList("ended").orEmpty().map { parse(it, now) }
                val next = page.getLong("cursor")
                val gap = next - rows.size != cursor
                if (gap || rows.isNotEmpty()) orderedHistory = null
                if (gap) history.clear()
                rows.forEach { history.addLast(it) }
                while (history.size > 1024) history.removeFirst()
                cursor = next
                if (!page.getBoolean("more")) break
                require(++chunks <= 48)
                page = requireNotNull(query("more"))
            }
            val ended = orderedHistory ?: history.sortedByDescending { it.start }.also { orderedHistory = it }
            return RequestScreen(
                session, live, ended, first.getInt("total"),
                (first.getLong("until") - first.getLong("elapsed")).coerceAtLeast(0),
                first.getBoolean("frozen"), first.getBoolean("partial"),
                when {
                    first.getBoolean("failed") -> R.string.requests_error
                    !first.getBoolean("ready") -> R.string.requests_waiting
                    else -> 0
                },
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Never log a Binder exception with the content of a connection row.
            return RequestScreen(error = R.string.requests_error)
        }
    }

    private companion object {
        val EMPTY_APP = App("", "", null)
    }
}
