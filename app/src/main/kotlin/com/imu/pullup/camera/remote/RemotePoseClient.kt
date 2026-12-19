package com.imu.pullup.camera.remote

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * HTTP client for the Mac pose server (docs/remote-pose-protocol.md).
 * UNVERIFIED: written without compiling. Needs android.permission.INTERNET and cleartext
 * traffic allowed for the host. Calls block; use one background thread (not the main thread).
 * Never throws; on failure returns null and sets [lastError].
 */
class RemotePoseClient(
    @Volatile var host: String = RemoteProtocol.DEFAULT_HOST,
    @Volatile var port: Int = RemoteProtocol.DEFAULT_PORT,
) {
    @Volatile
    var lastError: String? = null
        private set

    private val jpegBuffer = ByteArrayOutputStream(64 * 1024)

    private fun base() = "http://$host:$port"

    fun health(): RemoteHealth? {
        var c: HttpURLConnection? = null
        return try {
            c = open("/health")
            c.requestMethod = "GET"
            val code = c.responseCode
            val body = drain(c, code)
            if (code != 200) {
                lastError = "health http $code"
                null
            } else {
                RemoteProtocol.parseHealth(body).also { if (it == null) lastError = "health bad json" }
            }
        } catch (e: Exception) {
            lastError = "health ${e.javaClass.simpleName}"
            null
        }
    }

    fun infer(jpeg: ByteArray, rotationDegrees: Int, tNanos: Long): RemoteResult? {
        return try {
            val c = open("/pose")
            c.requestMethod = "POST"
            c.doOutput = true
            c.setFixedLengthStreamingMode(jpeg.size)
            c.setRequestProperty("Content-Type", "image/jpeg")
            for ((k, v) in RemoteProtocol.requestHeaders(rotationDegrees, tNanos)) {
                c.setRequestProperty(k, v)
            }
            c.outputStream.use { it.write(jpeg) }
            val code = c.responseCode
            val body = drain(c, code)
            if (code != 200) {
                lastError = "pose http $code"
                return null
            }
            val r = RemoteProtocol.parsePose(body, tNanos)
            if (r == null) {
                lastError = "pose bad json"
                return null
            }
            // Always stamp with our own clock value, not the echo.
            r.copy(frame = r.frame.copy(tNanos = tNanos))
        } catch (e: Exception) {
            lastError = "pose ${e.javaClass.simpleName}"
            null
        }
    }

    /** Not thread-safe across callers (shared buffer); synchronised for safety. */
    @Synchronized
    fun bitmapToJpeg(bitmap: Bitmap, quality: Int = 80): ByteArray {
        jpegBuffer.reset()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(1, 100), jpegBuffer)
        return jpegBuffer.toByteArray()
    }

    private fun open(path: String): HttpURLConnection {
        val c = URL(base() + path).openConnection() as HttpURLConnection
        c.connectTimeout = CONNECT_TIMEOUT_MS
        c.readTimeout = READ_TIMEOUT_MS
        c.useCaches = false
        c.setRequestProperty("Connection", "keep-alive")
        return c
    }

    /** Read the whole body (also error bodies) so the socket returns to the keep-alive pool. */
    private fun drain(c: HttpURLConnection, code: Int): String {
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        return stream?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
    }

    companion object {
        const val CONNECT_TIMEOUT_MS = 300
        const val READ_TIMEOUT_MS = 400
    }
}
