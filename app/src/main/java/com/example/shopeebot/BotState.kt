package com.example.shopeebot

import android.graphics.Bitmap
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

data class TapStep(
    val x: Float,
    val y: Float,
    val delayMs: Long,
    val group: List<Pair<Float, Float>> = emptyList(),
    val kind: Char = 'T',
    val param: Long = 0L
)

object BotState {
    @Volatile var armed = false
    @Volatile var startAt = 0L
    @Volatile var stopAt = 0L
    @Volatile var variants: List<String> = emptyList()
    @Volatile var serviceRunning = false

    @Volatile
    var status: String = "Siap"
        set(value) {
            field = value
            logStatus(value)
        }

    // selisih jam server - jam HP (ms)
    @Volatile var clockOffset = 0L

    @Volatile var debugAt = 0L
    @Volatile var debugResult = ""

    @Volatile var refreshAt = 0L
    @Volatile var refreshMethod = 1
    @Volatile var refreshLink = ""
    @Volatile var preloadAt = 0L
    @Volatile var preloadLink = ""
    @Volatile var preflightAt = 0L

    @Volatile var tapArmed = false
    @Volatile var tapAt = 0L
    @Volatile var tapNext = 0L
    @Volatile var tapLeft = 0
    @Volatile var tapXPct = 84f
    @Volatile var tapYPct = 94.5f

    @Volatile var seqText = ""
    @Volatile var seqArmed = false
    @Volatile var seqSteps: List<TapStep> = emptyList()
    @Volatile var seqIndex = 0
    @Volatile var seqNext = 0L
    @Volatile var seqStartAt = 0L
    @Volatile var seqWaitIdx = 1
    @Volatile var recordAt = 0L

    // Solver captcha puzzle geser (SadCaptcha). Semua area dalam % layar.
    @Volatile var captchaOn = false
    @Volatile var captchaKey = ""
    @Volatile var captchaPuzzleRect = "8,28,92,52"   // kiri,atas,kanan,bawah gambar puzzle
    @Volatile var captchaPieceRect = "8,28,24,52"    // kiri,atas,kanan,bawah potongan puzzle
    @Volatile var captchaHandle = "14,62"            // x,y tombol geser
    @Volatile var captchaScale = 1.0f                // pengali jarak geser
    @Volatile var captchaTestAt = 0L
    @Volatile var captchaResult = "Belum ada percobaan"
    @Volatile var captchaState = 0      // 1 = berhasil, -1 = gagal, 0 = belum / tidak pasti
    @Volatile var captchaOk = 0
    @Volatile var captchaBad = 0
    @Volatile var lastPuzzle: Bitmap? = null
    @Volatile var lastPiece: Bitmap? = null

    fun nowMs(): Long = System.currentTimeMillis() + clockOffset

    private val logLines = ArrayDeque<String>()
    private val logFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private var lastLogged = ""

    @Synchronized
    private fun logStatus(value: String) {
        val skip = value.contains("menunggu", ignoreCase = true) &&
            value.contains("detik", ignoreCase = true)
        if (skip || value == lastLogged) return
        lastLogged = value
        logLines.addLast("${logFmt.format(Date(nowMs()))}  $value")
        while (logLines.size > 300) logLines.removeFirst()
    }

    @Synchronized
    fun logText(last: Int): String = logLines.toList().takeLast(last).joinToString("\n")
}
