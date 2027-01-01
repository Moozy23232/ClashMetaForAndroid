package com.github.kr328.clash.util

import android.net.Network
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.EmptyCoroutineContext
import org.json.JSONObject
import java.net.URL
import java.net.InetAddress
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

/**
 * Consent-gated, single-request egress lookup. The endpoint observes the IP that
 * actually reached it, not a nominated selector or the physical device.
 * No credentials, profile identifiers, node names or scheduled queries.
 * Field reference: https://ipquery.io/developers/fields
 */
internal object ExitIpProbe {
    enum class Type { RESIDENTIAL, HOSTING, MOBILE, UNKNOWN }
    data class Result(val ip: String, val country: String?, val organization: String?, val type: Type, val score: Int?)

    // A service transition, a proxy-only service, or another app's VPN must
    // never turn a request for our running VPN into a direct-network lookup.
    fun routeAllowed(
        running: Boolean, serviceRunning: Boolean, vpnReady: Boolean,
        vpnTransport: Boolean, ownerMatches: Boolean,
        confirmedSystem: Boolean = false,
    ): Boolean {
        if (running != serviceRunning) return false
        return if (running) vpnReady && vpnTransport && ownerMatches
        else !vpnReady && confirmedSystem && !(vpnTransport && ownerMatches)
    }

    fun classify(mobile: Boolean?, datacenter: Boolean?): Type = when {
        datacenter == true -> Type.HOSTING
        mobile == true -> Type.MOBILE
        mobile == false && datacenter == false -> Type.RESIDENTIAL
        else -> Type.UNKNOWN
    }

    // Local estimate, not a speed test or an assurance that an address is safe.
    // Hosting and the individual flags reduce confidence; never treat absent
    // booleans as false. The provider's policy risk score is an additional cap.
    fun score(type: Type, vpn: Boolean?, proxy: Boolean?, tor: Boolean?, providerRisk: Int? = null): Int? {
        if (type == Type.UNKNOWN || vpn == null || proxy == null || tor == null) return null
        val base = (100 - (if (type == Type.HOSTING) 25 else 0) -
            (if (vpn) 15 else 0) - (if (proxy) 20 else 0) - (if (tor) 70 else 0)).coerceIn(0, 100)
        return if (providerRisk != null && providerRisk in 0..100) minOf(base, 100 - providerRisk) else base
    }

    private fun JSONObject?.flag(name: String): Boolean? = this?.opt(name) as? Boolean
    private fun JSONObject?.field(name: String): String? = (this?.opt(name) as? String)
        ?.trim()?.take(200)?.takeIf { it.isNotEmpty() }

    fun parse(json: JSONObject): Result {
        val ip = requireNotNull(json.field("ip"))
        // Permit numeric literals only: validation never makes another network request.
        require(ip.length <= 45 &&
            ip.all { (it in '0'..'9') || (it in 'A'..'F') || (it in 'a'..'f') || it == ':' || it == '.' } &&
            (ip.contains('.') || ip.contains(':')))
        if (!ip.contains(':')) {
            val parts = ip.split('.')
            require(parts.size == 4 && parts.all { part ->
                part.isNotEmpty() && part.all(Char::isDigit) && (part.toIntOrNull() ?: -1) in 0..255
            })
        } else {
            // Colon-containing numeric IPv6 literals are parsed without DNS.
            InetAddress.getByName(ip)
        }
        val country = json.optJSONObject("location").field("country_code")
            ?.uppercase(Locale.ROOT)?.takeIf { it.length == 2 && it[0] in 'A'..'Z' && it[1] in 'A'..'Z' }
        val isp = json.optJSONObject("isp")
        val risk = json.optJSONObject("risk")
        val type = classify(risk.flag("is_mobile"), risk.flag("is_datacenter"))
        val providerRisk = (risk?.opt("risk_score") as? Number)?.toInt()?.takeIf { it in 0..100 }
        return Result(ip, country, isp.field("org") ?: isp.field("isp") ?: isp.field("asn"),
            type, score(type, risk.flag("is_vpn"), risk.flag("is_proxy"), risk.flag("is_tor"), providerRisk))
    }

    // The URL handler on the default path owns VPN, PAC and proxy exclusion decisions.
    // Never nominate a physical interface or retry on a different route.
    @RequiresApi(Build.VERSION_CODES.M)
    internal fun open(url: URL, vpn: Network?) =
        (if (vpn == null) url.openConnection() else vpn.openConnection(url)) as HttpsURLConnection

    @RequiresApi(Build.VERSION_CODES.M)
    suspend fun query(vpn: Network?): Result = withContext(Dispatchers.IO) {
        ensureActive()
        val url = URL("https://api.ipquery.io/?format=json")
        val connection = open(url, vpn)
        suspendCancellableCoroutine { continuation ->
            // Cancellation can arrive on the UI thread during a blocking TLS/read call.
            continuation.invokeOnCancellation {
                Dispatchers.IO.dispatch(EmptyCoroutineContext) { runCatching { connection.disconnect() } }
            }
            try {
                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.setRequestProperty("Accept", "application/json")
                ensureActive()
                val status = connection.responseCode
                if (status != 200) throw NetworkProblem.HttpStatus(status)
                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val output = StringBuilder()
                    val buffer = CharArray(1024)
                    while (true) {
                        ensureActive()
                        val count = reader.read(buffer)
                        if (count < 0) break
                        if (output.length + count > 65536) throw NetworkProblem.InvalidBody()
                        output.append(buffer, 0, count)
                    }
                    output.toString()
                }
                ensureActive()
                val result = try {
                    parse(JSONObject(body))
                } catch (_: org.json.JSONException) {
                    throw NetworkProblem.InvalidBody()
                } catch (_: IllegalArgumentException) {
                    throw NetworkProblem.InvalidBody()
                } catch (_: java.net.UnknownHostException) {
                    // Only numeric literals are parsed here. This is a malformed IPv6 reply.
                    throw NetworkProblem.InvalidBody()
                }
                continuation.resumeWith(kotlin.Result.success(result))
            } catch (e: Exception) {
                continuation.resumeWith(kotlin.Result.failure(e))
            } finally {
                connection.disconnect()
            }
        }
    }
}
