package com.github.kr328.clash.util

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.*
import org.junit.Test

class NetworkProblemTest {
    @Test fun classifyWithoutExportingExceptionText() {
        val sensitive = "private.invalid"
        for ((cause, result) in listOf(
            UnknownHostException(sensitive) to NetworkProblem.DNS,
            ConnectException(sensitive) to NetworkProblem.CONNECT,
            SSLHandshakeException(sensitive) to NetworkProblem.TLS,
            SocketTimeoutException(sensitive) to NetworkProblem.TIMEOUT,
            NetworkProblem.InvalidBody() to NetworkProblem.RESPONSE,
            NetworkProblem.HttpStatus(429) to NetworkProblem.LIMITED,
            NetworkProblem.HttpStatus(503) to NetworkProblem.HTTP,
            IOException(sensitive) to NetworkProblem.FAILED,
        )) assertEquals(result, NetworkProblem.fromException(cause))
        for (status in listOf("DNS", "TLS", "TIMEOUT", "CONNECT")) {
            assertEquals(status, NetworkProblem.fromCheck(status)?.name)
        }
        assertEquals(NetworkProblem.FAILED, NetworkProblem.fromCheck(sensitive))
        assertEquals(NetworkProblem.UNAVAILABLE, NetworkProblem.fromCheck("NOT_FOUND"))
        assertNull(NetworkProblem.fromCheck(""))
        assertNull(NetworkProblem.fromCheck("CANCELLED"))
    }
}
