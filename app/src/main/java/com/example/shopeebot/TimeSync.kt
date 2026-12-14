package com.example.shopeebot

import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Mengukur selisih jam server dan jam HP dari header "Date" (resolusi 1 detik).
 * Caranya: polling cepat sampai detik di header berganti, lalu perkirakan
 * kapan pergantian itu terjadi menurut jam HP. Akurasi kira-kira +-100 ms.
 */
object TimeSync {
    fun measureOffset(): Long? {
        for (host in listOf("https://shopee.co.id", "https://www.google.com")) {
            val r = tryHost(host)
            if (r != null) return r
        }
        return null
    }

    private fun request(host: String): Triple<Long, Long, String?> {
        val t0 = System.currentTimeMillis()
        val c = URL(host).openConnection() as HttpURLConnection
        c.requestMethod = "HEAD"
        c.useCaches = false
        c.instanceFollowRedirects = false
        c.connectTimeout = 3000
        c.readTimeout = 3000
        val d = c.getHeaderField("Date")
        val t1 = System.currentTimeMillis()
        return Triple(t0, t1, d)
    }

    private fun tryHost(host: String): Long? {
        val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("GMT")
        try {
            request(host) // pemanasan (handshake TLS)
            var prevSec = -1L
            var prevMid = 0L
            val deadline = System.currentTimeMillis() + 6000
            while (System.currentTimeMillis() < deadline) {
                val (t0, t1, d) = request(host)
                if (d != null) {
                    val sec = fmt.parse(d)?.time ?: -1L
                    val mid = (t0 + t1) / 2
                    if (prevSec > 0 && sec != prevSec) {
                        return sec - (prevMid + mid) / 2
                    }
                    prevSec = sec
                    prevMid = mid
                }
                Thread.sleep(50)
            }
        } catch (e: Exception) {
        }
        return null
    }
}
