package com.github.kr328.clash.remote

import android.content.Context
import android.net.Uri
import com.github.kr328.clash.common.constants.Authorities
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.service.StatusProvider

class StatusClient(private val context: Context) {
    private val uri: Uri
        get() {
            return Uri.Builder()
                .scheme("content")
                .authority(Authorities.STATUS_PROVIDER)
                .build()
        }

    fun currentProfile(): String? {
        return try {
            val result = context.contentResolver.call(
                uri,
                StatusProvider.METHOD_CURRENT_PROFILE,
                null,
                null
            )

            result?.getString("name")
        } catch (e: Exception) {
            Log.w("Query current profile: $e", e)

            null
        }
    }

    data class RuntimeStatus(
        val running: Boolean,
        val vpnReady: Boolean,
        val startedAt: Long?,
        val revision: Long,
        val profileReady: Boolean,
    )

    fun runtimeStatus(): RuntimeStatus? = try {
        context.contentResolver.call(uri, StatusProvider.METHOD_RUNTIME_STATUS, null, null)
            ?.takeIf { it.containsKey("running") }
            ?.let { status ->
                RuntimeStatus(
                    status.getBoolean("running"),
                    status.getBoolean("vpnReady"),
                    status.getLong("runningSinceElapsed", -1L).takeIf { it >= 0 },
                    status.getLong("routeRevision", -1L),
                    status.getBoolean("profileReady"),
                )
            }
    } catch (_: Exception) {
        null
    }
}
