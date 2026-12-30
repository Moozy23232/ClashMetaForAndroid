package com.github.kr328.clash.util

import com.github.kr328.clash.design.R
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** No exception text, endpoint, proxy identifier or payload is retained in UI state. */
internal enum class NetworkProblem(val messageId: Int) {
    DNS(R.string.probe_dns),
    TIMEOUT(R.string.probe_timeout),
    TLS(R.string.probe_tls),
    CONNECT(R.string.probe_connect),
    HTTP(R.string.probe_http),
    LIMITED(R.string.probe_limited),
    RESPONSE(R.string.probe_response),
    UNAVAILABLE(R.string.probe_unavailable),
    FAILED(R.string.probe_failed);

    class HttpStatus(val status: Int) : IOException()
    class InvalidBody : IOException()

    companion object {
        fun fromCheck(code: String): NetworkProblem? = when (code) {
            "", "CANCELLED" -> null
            "TIMEOUT" -> TIMEOUT
            "DNS" -> DNS
            "TLS" -> TLS
            "CONNECT" -> CONNECT
            "NOT_FOUND" -> UNAVAILABLE
            else -> FAILED
        }

        fun fromException(error: Exception) = when (error) {
            is SocketTimeoutException -> TIMEOUT
            is UnknownHostException -> DNS
            is SSLException -> TLS
            is NoRouteToHostException, is ConnectException -> CONNECT
            is HttpStatus -> if (error.status == 429) LIMITED else HTTP
            is InvalidBody -> RESPONSE
            else -> FAILED
        }
    }
}
