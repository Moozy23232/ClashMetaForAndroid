package com.github.kr328.clash.util

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** One static release download per check. Never sends credentials or queries the REST API. */
internal class AlphaReleaseClient(
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    class RateLimited(val retryAt: Long) : IOException()
    class MissingAsset : IOException()
    class AssetChanged : IOException()

    private val cdnHosts = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")
    private val cdnPath = Regex(
        "/github-production-release-asset/1517448572/[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}"
    )
    private val fileName = Regex(
        """cmfa-[0-9]{1,5}\.[0-9]{1,5}\.[0-9]{1,5}-alpha-(arm64-v8a|armeabi-v7a|x86_64|x86|universal)-release\.apk"""
    )

    private fun redirect(location: String): URL {
        val uri = URI(location)
        require(uri.scheme == "https" && uri.host in cdnHosts && uri.rawAuthority == uri.host &&
            uri.rawFragment == null && cdnPath.matches(uri.rawPath))
        return uri.toURL()
    }

    internal fun retryAt(header: String?, now: Long): Long {
        val value = header?.trim() ?: return 0L
        val seconds = value.toLongOrNull()
        if (seconds != null) return if (seconds in 1..(Long.MAX_VALUE - now) / 1000)
            now + seconds * 1000 else 0L
        return try {
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
                isLenient = false
                timeZone = TimeZone.getTimeZone("GMT")
            }.parse(value)?.time?.takeIf { it > now } ?: 0L
        } catch (_: java.text.ParseException) {
            0L
        }
    }

    private fun <T> get(name: String, consume: (HttpURLConnection) -> T): T {
        require(name == AlphaUpdates.INDEX || fileName.matches(name))
        var url = URL(AlphaUpdates.DOWNLOAD + name)
        repeat(4) {
            val connection = open(url)
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 10_000
                connection.readTimeout = if (name == AlphaUpdates.INDEX) 12_000 else 30_000
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("Cache-Control", "no-cache")
                when (val code = connection.responseCode) {
                    200 -> return consume(connection)
                    301, 302, 303, 307, 308 ->
                        url = redirect(requireNotNull(connection.getHeaderField("Location")))
                    404 -> throw MissingAsset()
                    403, 429, 503 -> {
                        val retry = retryAt(connection.getHeaderField("Retry-After"), System.currentTimeMillis())
                        if (code == 503 && retry == 0L) throw IOException("Service unavailable")
                        throw RateLimited(retry)
                    }
                    else -> throw IOException("HTTP $code")
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    fun manifest(): AlphaUpdates.Manifest = get(AlphaUpdates.INDEX) { connection ->
        val length = connection.getHeaderField("Content-Length")?.toLong()
        require(length == null || length in 1..AlphaUpdates.MAX_JSON.toLong())
        val data = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(4096)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(data.size() + count <= AlphaUpdates.MAX_JSON)
                data.write(buffer, 0, count)
            }
        }
        require(length == null || length == data.size().toLong())
        AlphaHistory.parse(data.toString("UTF-8"))
    }

    /** Keep the UI honest about byte counts, with at most one update per
     * percentage point and 150 ms. Always deliver the verified final size. */
    internal class Progress(private val size: Long, private val report: (Long) -> Unit) {
        private var lastPercent = 0L
        private var lastTime: Long? = null

        fun read(bytes: Long, now: Long) {
            val percent = bytes * 100 / size
            if (percent <= lastPercent || percent >= 100) return
            val previous = lastTime
            if (previous != null && now - previous < 150_000_000L) return
            lastPercent = percent
            lastTime = now
            report(bytes)
        }
    }

    /** The fixed tag may have moved between the check and the user's confirmation. */
    fun download(
        asset: AlphaUpdates.Asset, directory: File, cancelled: () -> Boolean, progress: (Long) -> Unit,
    ): File = get(asset.name) { connection ->
        val length = connection.getHeaderField("Content-Length")?.toLong()
        if (length != null && length != asset.size) throw AssetChanged()
        require(directory.isDirectory || directory.mkdirs())
        val file = File.createTempFile("alpha-", ".apk", directory)
        var verified = false
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            val updates = Progress(asset.size, progress)
            connection.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled()) throw IOException("Cancelled")
                        val count = input.read(buffer)
                        if (count < 0) break
                        bytes += count
                        if (bytes > asset.size) throw AssetChanged()
                        sha.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        updates.read(bytes, System.nanoTime())
                    }
                }
            }
            require(!cancelled() && bytes == asset.size && file.length() == asset.size)
            val hash = sha.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
            if (hash != asset.sha256) throw AssetChanged()
            file.inputStream().use {
                require(it.read() == 0x50 && it.read() == 0x4b && it.read() == 3 && it.read() == 4)
            }
            if (cancelled()) throw IOException("Cancelled")
            progress(bytes)
            verified = true
            file
        } finally {
            if (!verified) file.delete()
        }
    }
}
