package com.example.shopeebot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.json.JSONObject
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.graphics.Color
import android.os.Build
import android.view.Display
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class BotService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private val chosen = mutableSetOf<String>()
    private var finalPressed = false
    private var captchaShown = false
    private var lastClick = 0L
    private var captchaSolving = false
    private var captchaTries = 0
    private var captchaNextTry = 0L

    private val entryButtons = listOf("Beli Dengan Voucher", "Beli Sekarang")
    private val finalButton = "Buat Pesanan"

    private val tick = object : Runnable {
        override fun run() {
            try {
                step()
            } catch (e: Exception) {
                BotState.status = "Error: ${e.message}"
            }
            handler.postDelayed(this, if (BotState.tapArmed || BotState.seqArmed) 20L else 150L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        BotState.serviceRunning = true
        handler.post(tick)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        BotState.serviceRunning = false
        handler.removeCallbacks(tick)
        super.onDestroy()
    }

    private fun resetRun() {
        chosen.clear()
        finalPressed = false
        captchaShown = false
        captchaTries = 0
    }

    private fun step() {
        if (BotState.debugAt > 0 && BotState.nowMs() >= BotState.debugAt) {
            BotState.debugAt = 0
            BotState.debugResult = snapshot()
        }
        if (BotState.captchaTestAt > 0 && BotState.nowMs() >= BotState.captchaTestAt) {
            BotState.captchaTestAt = 0
            solveCaptcha(true)
        }
        if (BotState.recordAt > 0) {
            val left = BotState.recordAt - BotState.nowMs()
            if (left <= 0) {
                BotState.recordAt = 0
                startRecording()
            } else {
                BotState.status = "Rekam mulai ${left / 1000} detik lagi, buka layar yang mau direkam"
            }
            return
        }
        if (BotState.refreshAt > 0 && BotState.nowMs() >= BotState.refreshAt) {
            BotState.refreshAt = 0
            doRefresh()
        }
        if (BotState.preflightAt > 0 && BotState.nowMs() >= BotState.preflightAt) {
            BotState.preflightAt = 0
            BotState.status = "1 menit lagi: pastikan sudah login & Shopee terbuka di halaman yang benar"
            vibrate()
        }
        if (BotState.preloadAt > 0 && BotState.nowMs() >= BotState.preloadAt) {
            BotState.preloadAt = 0
            openShopeeLink(BotState.preloadLink, "Pre-load: membuka halaman produk")
        }
        if (BotState.seqArmed) {
            seqStep()
            return
        }
        if (BotState.tapArmed) {
            tapStep()
            return
        }
        if (!BotState.armed) {
            resetRun()
            return
        }
        val now = BotState.nowMs()
        if (now < BotState.startAt) {
            BotState.status = "Menunggu ${(BotState.startAt - now) / 1000} detik..."
            return
        }
        if (now > BotState.stopAt) {
            BotState.armed = false
            BotState.status = "Waktu habis (tombol tidak ketemu atau stok habis)"
            return
        }
        if (now - lastClick < 300) return

        val root = rootInActiveWindow
        if (root == null) {
            BotState.status = "Tidak bisa membaca layar (root kosong)"
            return
        }
        val pkg = root.packageName?.toString() ?: ""
        if (!pkg.startsWith("com.shopee")) {
            BotState.status = "Menunggu layar Shopee (sekarang: $pkg)"
            return
        }

        val nodes = ArrayList<AccessibilityNodeInfo>()
        collect(root, nodes)
        if (nodes.isEmpty()) {
            BotState.status = "Di Shopee, tapi tidak ada teks yang terbaca"
            return
        }

        // 1) Captcha: solver otomatis (kalau diaktifkan) atau tunggu kamu geser manual
        if (isCaptcha(nodes)) {
            if (BotState.captchaOn && BotState.captchaKey.isNotBlank() &&
                Build.VERSION.SDK_INT >= 30 && captchaTries < 3
            ) {
                BotState.status = "CAPTCHA terdeteksi, solver otomatis bekerja (percobaan ${captchaTries + 1}/3)..."
                if (!captchaSolving && now >= captchaNextTry) solveCaptcha(false)
                return
            }
            if (!captchaShown) {
                captchaShown = true
                vibrate()
            }
            BotState.status = "CAPTCHA! Geser manual sekarang, bot menunggu..."
            return
        }
        captchaShown = false
        captchaTries = 0

        // 2) Halaman checkout
        val fin = find(nodes, finalButton)
        if (fin != null) {
            BotState.status = "Menekan Buat Pesanan"
            click(fin)
            finalPressed = true
            lastClick = now
            return
        }

        // 3) Tombol Buat Pesanan sudah hilang setelah ditekan = berhasil
        if (finalPressed) {
            BotState.armed = false
            BotState.status = "Selesai. Cek aplikasi Shopee untuk pembayaran."
            vibrate()
            return
        }

        // 4) Pop-up varian (ada tulisan "Jumlah")
        if (find(nodes, "Jumlah", exact = true) != null) {
            for (v in BotState.variants) {
                if (v !in chosen) {
                    chosen.add(v) // sekali saja, supaya tidak ter-unselect
                    val node = find(nodes, v, exact = true)
                    if (node != null) {
                        BotState.status = "Pilih varian: $v"
                        click(node)
                        lastClick = now
                        return
                    }
                }
            }
            val buy = find(nodes, "Beli Sekarang")
            if (buy != null) {
                BotState.status = "Menekan Beli Sekarang"
                click(buy)
                lastClick = now
            }
            return
        }

        // 5) Halaman produk
        for (label in entryButtons) {
            val node = find(nodes, label)
            if (node != null) {
                BotState.status = "Menekan $label"
                click(node)
                lastClick = now
                return
            }
        }
        BotState.status = "Di Shopee, tombol belum ketemu (${nodes.size} teks terbaca)"
    }

    private fun doRefresh() {
        if (BotState.refreshMethod == 2 && BotState.refreshLink.isNotEmpty()) {
            try {
                val i = Intent(Intent.ACTION_VIEW, Uri.parse(BotState.refreshLink))
                    .setPackage("com.shopee.id")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(i)
                BotState.status = "Refresh: membuka ulang link produk"
                return
            } catch (e: Exception) {
                // gagal, pakai geser turun
            }
        }
        val dm = realMetrics()
        val x = dm.widthPixels * 0.5f
        val p = Path().apply {
            moveTo(x, dm.heightPixels * 0.30f)
            lineTo(x, dm.heightPixels * 0.70f)
        }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 350))
            .build()
        dispatchGesture(g, null, null)
        BotState.status = "Refresh: geser turun"
    }

    private fun realMetrics(): DisplayMetrics {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        return dm
    }

    private fun tapPct(xPct: Float, yPct: Float) {
        val dm = realMetrics()
        val x = dm.widthPixels * xPct / 100f
        val y = dm.heightPixels * yPct / 100f
        val p = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 50))
            .build()
        dispatchGesture(g, null, null)
    }

    private fun seqStep() {
        val steps = BotState.seqSteps
        val now = BotState.nowMs()
        val i = BotState.seqIndex
        if (i >= steps.size) {
            BotState.seqArmed = false
            BotState.status = "Urutan tap selesai. Cek layar Shopee."
            vibrate()
            return
        }
        val waits = (i + 1) >= BotState.seqWaitIdx
        val earliest = if (waits) maxOf(BotState.seqNext, BotState.seqStartAt) else BotState.seqNext
        if (now < earliest) {
            if (waits && BotState.seqNext <= now) {
                BotState.status = "Urutan tap: langkah ${i + 1} menunggu ${(earliest - now) / 1000} detik..."
            }
            return
        }
        val s = steps[i]
        if (s.group.isNotEmpty()) {
            groupStep(s, i, now)
            return
        }
        if (s.kind == 'W') {
            waitStep(s, i, now)
            return
        }
        if (s.kind == 'K') {
            retryStep(s, i, now)
            return
        }
        tapPct(s.x, s.y)
        BotState.seqNext = now + s.delayMs
        BotState.seqIndex = i + 1
        BotState.status = "Tap langkah ${i + 1} dari ${steps.size}"
    }

    private var shotPending = false
    private var shotRetryAt = 0L

    private fun groupStep(s: TapStep, i: Int, now: Long) {
        if (Build.VERSION.SDK_INT < 30) {
            BotState.seqArmed = false
            BotState.status = "Pilih varian otomatis butuh Android 11 ke atas"
            return
        }
        if (shotPending || now < shotRetryAt) return
        shotPending = true
        BotState.status = "Langkah ${i + 1}: cek varian yang tersedia..."
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    shotPending = false
                    try {
                        handleGroup(result, s, i)
                    } catch (e: Exception) {
                        shotRetryAt = BotState.nowMs() + 500
                        BotState.status = "Error varian: ${e.message}"
                    }
                }

                override fun onFailure(errorCode: Int) {
                    shotPending = false
                    shotRetryAt = BotState.nowMs() + 500
                    BotState.status = "Screenshot gagal (kode $errorCode), mencoba lagi"
                }
            }
        )
    }

    private fun handleGroup(result: AccessibilityService.ScreenshotResult, s: TapStep, i: Int) {
        val hw = result.hardwareBuffer
        val hwBmp = Bitmap.wrapHardwareBuffer(hw, result.colorSpace)
        val bmp = hwBmp?.copy(Bitmap.Config.ARGB_8888, false)
        hwBmp?.recycle()
        hw.close()
        if (bmp == null) {
            shotRetryAt = BotState.nowMs() + 500
            BotState.status = "Gagal membaca screenshot"
            return
        }
        val w = bmp.width
        val h = bmp.height
        val hx = (w * 0.075f).toInt()
        val hy = (h * 0.012f).toInt()
        var chosen: Pair<Float, Float>? = null
        var selected = false
        val info = StringBuilder()
        for (pt in s.group) {
            val cx = (pt.first / 100f * w).toInt()
            val cy = (pt.second / 100f * h).toInt()
            var dark = 0
            var red = 0
            for (yy in (cy - hy).coerceAtLeast(0)..(cy + hy).coerceAtMost(h - 1)) {
                for (xx in (cx - hx).coerceAtLeast(0)..(cx + hx).coerceAtMost(w - 1)) {
                    val c = bmp.getPixel(xx, yy)
                    val r = Color.red(c)
                    val g = Color.green(c)
                    val b = Color.blue(c)
                    if (r > 180 && g < 60 && b < 70) {
                        red++
                    } else if (0.299f * r + 0.587f * g + 0.114f * b < 120f) {
                        dark++
                    }
                }
            }
            info.append("[d$dark r$red]")
            if (red >= 25) {
                selected = true
            } else if (dark >= 25 && chosen == null) {
                chosen = pt
            }
        }
        bmp.recycle()

        if (!BotState.seqArmed || BotState.seqIndex != i) return
        val now = BotState.nowMs()
        val pick = chosen
        if (selected) {
            BotState.seqNext = now + s.delayMs
            BotState.seqIndex = i + 1
            BotState.status = "Langkah ${i + 1}: varian sudah terpilih, lewati $info"
        } else if (pick != null) {
            tapPct(pick.first, pick.second)
            BotState.seqNext = now + s.delayMs
            BotState.seqIndex = i + 1
            BotState.status = "Langkah ${i + 1}: pilih varian tersedia $info"
        } else {
            BotState.seqArmed = false
            BotState.status = "Semua varian di grup habis / tidak terbaca $info"
            vibrate()
        }
    }

    private fun openShopeeLink(link: String, msg: String): Boolean {
        if (link.isEmpty()) return false
        return try {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(link))
                .setPackage("com.shopee.id")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
            BotState.status = msg
            true
        } catch (e: Exception) {
            BotState.status = "Gagal membuka link dari service: ${e.message}"
            false
        }
    }

    private var stepIdx = -1
    private var stepStartedAt = 0L
    private var tries = 0
    private var checkAt = 0L

    private fun advance(i: Int, delayMs: Long) {
        BotState.seqNext = BotState.nowMs() + delayMs
        BotState.seqIndex = i + 1
        stepIdx = -1
    }

    private fun shoot(onBitmap: (Bitmap) -> Unit) {
        if (Build.VERSION.SDK_INT < 30) {
            BotState.seqArmed = false
            BotState.status = "Fitur ini butuh Android 11 ke atas"
            return
        }
        val now = BotState.nowMs()
        if (shotPending || now < shotRetryAt) return
        shotPending = true
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    shotPending = false
                    try {
                        val hw = result.hardwareBuffer
                        val hb = Bitmap.wrapHardwareBuffer(hw, result.colorSpace)
                        val bmp = hb?.copy(Bitmap.Config.ARGB_8888, false)
                        hb?.recycle()
                        hw.close()
                        if (bmp != null) {
                            onBitmap(bmp)
                            bmp.recycle()
                        } else {
                            shotRetryAt = BotState.nowMs() + 300
                        }
                    } catch (e: Exception) {
                        shotRetryAt = BotState.nowMs() + 300
                        BotState.status = "Error screenshot: ${e.message}"
                    }
                }

                override fun onFailure(errorCode: Int) {
                    shotPending = false
                    shotRetryAt = BotState.nowMs() + 300
                }
            }
        )
    }

    // Tombol dianggap "aktif" kalau area di sekitar titik dominan merah/oranye
    private fun isActive(bmp: Bitmap, xPct: Float, yPct: Float): Boolean {
        val w = bmp.width
        val h = bmp.height
        val cx = (xPct / 100f * w).toInt()
        val cy = (yPct / 100f * h).toInt()
        val hx = (w * 0.04f).toInt()
        val hy = (h * 0.008f).toInt()
        var total = 0
        var hot = 0
        for (yy in (cy - hy).coerceAtLeast(0)..(cy + hy).coerceAtMost(h - 1)) {
            for (xx in (cx - hx).coerceAtLeast(0)..(cx + hx).coerceAtMost(w - 1)) {
                val c = bmp.getPixel(xx, yy)
                total++
                if (Color.red(c) > 170 && Color.green(c) < 120 && Color.blue(c) < 120) hot++
            }
        }
        return total > 0 && hot * 100 / total >= 35
    }

    // W: tunggu sampai tombol berwarna merah/oranye (aktif), lalu langsung tap
    private fun waitStep(s: TapStep, i: Int, now: Long) {
        if (stepIdx != i) {
            stepIdx = i
            stepStartedAt = now
        }
        if (now - stepStartedAt > s.param) {
            tapPct(s.x, s.y)
            advance(i, s.delayMs)
            BotState.status = "Langkah ${i + 1}: waktu tunggu habis, tap saja"
            return
        }
        BotState.status = "Langkah ${i + 1}: menunggu tombol aktif (warna merah)"
        shoot { bmp ->
            if (BotState.seqArmed && BotState.seqIndex == i && isActive(bmp, s.x, s.y)) {
                tapPct(s.x, s.y)
                advance(i, s.delayMs)
                BotState.status = "Langkah ${i + 1}: tombol aktif, tap!"
            }
        }
    }

    // K: tap, lalu cek. Kalau tombol masih sama (belum berubah) ulangi, maksimal param kali
    private fun retryStep(s: TapStep, i: Int, now: Long) {
        if (stepIdx != i) {
            stepIdx = i
            tries = 0
            checkAt = 0L
        }
        if (tries == 0) {
            tapPct(s.x, s.y)
            tries = 1
            checkAt = now + s.delayMs
            BotState.status = "Langkah ${i + 1}: tap ke-1"
            return
        }
        if (now < checkAt) return
        shoot { bmp ->
            if (!BotState.seqArmed || BotState.seqIndex != i) return@shoot
            val t = BotState.nowMs()
            if (!isActive(bmp, s.x, s.y)) {
                advance(i, 0L)
                BotState.status = "Layar berubah setelah tap (captcha / verifikasi / pesanan berhasil?). CEK HP SEKARANG."
                vibrate()
            } else if (tries >= s.param) {
                advance(i, 0L)
                BotState.status = "Batas percobaan ($tries) tercapai, retry berhenti"
                vibrate()
            } else {
                tapPct(s.x, s.y)
                tries++
                checkAt = t + s.delayMs
                BotState.status = "Langkah ${i + 1}: retry ke-$tries"
            }
        }
    }

    private var overlay: FrameLayout? = null
    private val recorded = ArrayList<FloatArray>()

    private fun closeOverlay() {
        val o = overlay ?: return
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(o)
        } catch (e: Exception) {
        }
        overlay = null
    }

    private fun startRecording() {
        closeOverlay()
        recorded.clear()
        val dm = realMetrics()
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        var inGroup = false
        var mode = 0
        var count = 0
        val groupPts = ArrayList<Float>()
        val modeNames = listOf("MODE: TAP BIASA", "MODE: TUNGGU TOMBOL AKTIF (W)", "MODE: TAP + RETRY (K)")

        val frame = FrameLayout(this)
        frame.setBackgroundColor(Color.argb(40, 255, 0, 0))

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(220, 0, 0, 0))
            setPadding(16, 16, 16, 16)
        }
        val hint = TextView(this).apply {
            text = "REKAM: tap titik berurutan (tidak diteruskan ke Shopee).\n" +
                "GRUP = pilih salah satu varian yang tersedia. " +
                "W = tunggu tombol jadi merah lalu tap. K = tap, ulangi bila layar belum berubah (maks 3x)."
            setTextColor(Color.WHITE)
            textSize = 12f
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val doneBtn = Button(this).apply { text = "SELESAI (0)" }
        val groupBtn = Button(this).apply { text = "GRUP: MULAI" }
        val cancelBtn = Button(this).apply { text = "BATAL" }
        val modeBtn = Button(this).apply { text = modeNames[0] }
        row.addView(doneBtn)
        row.addView(groupBtn)
        row.addView(cancelBtn)
        topBar.addView(hint)
        topBar.addView(row)
        topBar.addView(modeBtn)
        frame.addView(
            topBar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )

        fun closeGroup() {
            if (groupPts.size >= 2) {
                val arr = FloatArray(groupPts.size + 1)
                arr[0] = -1f
                for (k in groupPts.indices) arr[k + 1] = groupPts[k]
                recorded.add(arr)
            }
            groupPts.clear()
            inGroup = false
            groupBtn.text = "GRUP: MULAI"
        }

        frame.setOnTouchListener { v, ev ->
            if (ev.action == MotionEvent.ACTION_UP) {
                val rx = ev.rawX
                val ry = ev.rawY
                val xp = rx / dm.widthPixels * 100f
                val yp = ry / dm.heightPixels * 100f
                count++
                if (inGroup) {
                    groupPts.add(xp)
                    groupPts.add(yp)
                } else if (mode == 1) {
                    recorded.add(floatArrayOf(-2f, xp, yp))
                } else if (mode == 2) {
                    recorded.add(floatArrayOf(-3f, xp, yp))
                } else {
                    recorded.add(floatArrayOf(xp, yp))
                }
                val loc = IntArray(2)
                v.getLocationOnScreen(loc)
                val size = 80
                val markerColor = if (inGroup) {
                    Color.argb(220, 0, 80, 220)
                } else if (mode == 1) {
                    Color.argb(220, 255, 140, 0)
                } else if (mode == 2) {
                    Color.argb(220, 140, 0, 200)
                } else {
                    Color.argb(220, 220, 0, 0)
                }
                val marker = TextView(this).apply {
                    text = "$count"
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(markerColor)
                    }
                }
                val mlp = FrameLayout.LayoutParams(size, size).apply {
                    leftMargin = (rx - loc[0] - size / 2).toInt()
                    topMargin = (ry - loc[1] - size / 2).toInt()
                }
                (v as FrameLayout).addView(marker, mlp)
                doneBtn.text = "SELESAI ($count)"
            }
            true
        }

        groupBtn.setOnClickListener {
            if (!inGroup) {
                inGroup = true
                groupPts.clear()
                groupBtn.text = "TUTUP GRUP"
            } else {
                closeGroup()
            }
        }
        modeBtn.setOnClickListener {
            mode = (mode + 1) % 3
            modeBtn.text = modeNames[mode]
        }

        doneBtn.setOnClickListener {
            if (inGroup) closeGroup()
            val sb = StringBuilder(BotState.seqText)
            if (sb.isNotEmpty() && !sb.endsWith("\n")) sb.append("\n")
            for (pt in recorded) {
                if (pt[0] == -1f) {
                    sb.append("P,700")
                    var k = 1
                    while (k + 1 < pt.size) {
                        sb.append(String.format(Locale.US, ",%.1f,%.1f", pt[k], pt[k + 1]))
                        k += 2
                    }
                    sb.append("\n")
                } else if (pt[0] == -2f) {
                    sb.append(String.format(Locale.US, "W,%.1f,%.1f,700,6000\n", pt[1], pt[2]))
                } else if (pt[0] == -3f) {
                    sb.append(String.format(Locale.US, "K,%.1f,%.1f,1000,3\n", pt[1], pt[2]))
                } else {
                    sb.append(String.format(Locale.US, "%.1f,%.1f,700\n", pt[0], pt[1]))
                }
            }
            BotState.seqText = sb.toString()
            BotState.status = "Rekam selesai: ${recorded.size} baris ditambahkan"
            closeOverlay()
        }
        cancelBtn.setOnClickListener {
            BotState.status = "Rekam dibatalkan"
            closeOverlay()
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(frame, lp)
        overlay = frame
        BotState.status = "Mode rekam aktif: tap titik-titiknya"
    }

    private fun tapStep() {
        val now = BotState.nowMs()
        if (now < BotState.tapAt) {
            BotState.status = "Mode tap: menunggu ${(BotState.tapAt - now) / 1000} detik..."
            return
        }
        if (BotState.tapLeft > 0 && now >= BotState.tapNext) {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            val x = dm.widthPixels * BotState.tapXPct / 100f
            val y = dm.heightPixels * BotState.tapYPct / 100f
            val p = Path().apply { moveTo(x, y) }
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(p, 0, 50))
                .build()
            dispatchGesture(g, null, null)
            BotState.tapLeft--
            BotState.tapNext = now + 700
            BotState.status = "Tap di (${x.toInt()}, ${y.toInt()}), sisa ${BotState.tapLeft}"
        }
        if (BotState.tapLeft <= 0) {
            BotState.tapArmed = false
            BotState.status = "Mode tap selesai. Cek layar Shopee."
            vibrate()
        }
    }

    private fun snapshot(): String {
        val sb = StringBuilder()
        val ws = windows
        sb.append("Jumlah window: ${ws.size}\n")
        for (w in ws) {
            val r = w.root
            var cnt = -1
            if (r != null) {
                val l = ArrayList<AccessibilityNodeInfo>()
                collect(r, l)
                cnt = l.size
            }
            sb.append("- type=${w.type} aktif=${w.isActive} paket=${r?.packageName} teks=$cnt\n")
        }
        val root = rootInActiveWindow ?: return sb.toString() + "Root aktif kosong: layar tidak bisa dibaca"
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collect(root, nodes)
        val sample = nodes.take(20).joinToString(" | ") { label(it) }
        return sb.toString() + "Paket aktif: ${root.packageName}\nTeks terbaca: ${nodes.size}\n$sample"
    }

    private fun label(n: AccessibilityNodeInfo): String =
        (n.text?.toString() ?: n.contentDescription?.toString() ?: "").trim().lowercase()

    private fun collect(n: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (n == null) return
        if (label(n).isNotEmpty()) out.add(n)
        for (i in 0 until n.childCount) collect(n.getChild(i), out)
    }

    private fun find(
        nodes: List<AccessibilityNodeInfo>,
        text: String,
        exact: Boolean = false
    ): AccessibilityNodeInfo? {
        val t = text.lowercase()
        return nodes.firstOrNull {
            val l = label(it)
            if (exact) l == t else l.startsWith(t)
        }
    }

    private fun isCaptcha(nodes: List<AccessibilityNodeInfo>): Boolean =
        nodes.any {
            val l = label(it)
            l == "verifikasi" || l.startsWith("geser untuk") || l.startsWith("slide to")
        }

    private fun click(n: AccessibilityNodeInfo) {
        var c: AccessibilityNodeInfo? = n
        while (c != null && !c.isClickable) c = c.parent
        if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return

        val r = Rect()
        n.getBoundsInScreen(r)
        val p = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 40))
            .build()
        dispatchGesture(g, null, null)
    }

    // ---------- Solver captcha puzzle geser ----------

    private fun solveCaptcha(test: Boolean) {
        if (Build.VERSION.SDK_INT < 30) {
            BotState.status = "Solver captcha butuh Android 11 ke atas"
            return
        }
        if (captchaSolving) return
        if (BotState.captchaKey.isBlank()) {
            BotState.status = "Solver captcha: API key belum diisi"
            return
        }
        captchaSolving = true
        if (!test) captchaTries++
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val bmp = try {
                        val hw = result.hardwareBuffer
                        val hwBmp = Bitmap.wrapHardwareBuffer(hw, result.colorSpace)
                        val copy = hwBmp?.copy(Bitmap.Config.ARGB_8888, false)
                        hwBmp?.recycle()
                        hw.close()
                        copy
                    } catch (e: Exception) {
                        null
                    }
                    if (bmp == null) {
                        captchaFail("Solver captcha: gagal membaca screenshot")
                        return
                    }
                    Thread { runSolver(bmp) }.start()
                }

                override fun onFailure(errorCode: Int) {
                    captchaFail("Solver captcha: screenshot gagal (kode $errorCode)")
                }
            }
        )
    }

    private fun captchaFail(msg: String) {
        handler.post {
            captchaSolving = false
            captchaNextTry = BotState.nowMs() + 1000
            BotState.status = msg
        }
    }

    private fun parsePct(s: String, n: Int): List<Float>? {
        val v = s.split(",").mapNotNull { it.trim().toFloatOrNull() }
        return if (v.size == n) v else null
    }

    private fun cropPct(b: Bitmap, rect: String): Bitmap? {
        val r = parsePct(rect, 4) ?: return null
        val l = (b.width * r[0] / 100f).toInt().coerceIn(0, b.width - 2)
        val t = (b.height * r[1] / 100f).toInt().coerceIn(0, b.height - 2)
        val rr = (b.width * r[2] / 100f).toInt().coerceIn(l + 1, b.width)
        val bb = (b.height * r[3] / 100f).toInt().coerceIn(t + 1, b.height)
        return Bitmap.createBitmap(b, l, t, rr - l, bb - t)
    }

    private fun b64(b: Bitmap): String {
        val o = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.PNG, 100, o)
        return Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP)
    }

    private fun runSolver(bmp: Bitmap) {
        try {
            val pz = cropPct(bmp, BotState.captchaPuzzleRect)
            val pc = cropPct(bmp, BotState.captchaPieceRect)
            val hd = parsePct(BotState.captchaHandle, 2)
            if (pz == null || pc == null || hd == null) {
                captchaFail("Solver captcha: format area/tombol salah (pakai angka dipisah koma)")
                return
            }
            BotState.lastPuzzle = pz
            BotState.lastPiece = pc

            val url = URL(
                "https://www.sadcaptcha.com/api/v1/puzzle?licenseKey=" +
                    URLEncoder.encode(BotState.captchaKey.trim(), "UTF-8")
            )
            val body = JSONObject()
                .put("puzzleImageB64", b64(pz))
                .put("pieceImageB64", b64(pc))
                .toString()
            val c = url.openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.connectTimeout = 10000
            c.readTimeout = 15000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            if (code == 401) {
                captchaFail("Solver captcha: API key salah atau kredit habis")
                return
            }
            if (code == 400) {
                captchaFail("Solver captcha: jawaban tidak ketemu (cek area crop)")
                return
            }
            if (code != 200) {
                captchaFail("Solver captcha: server membalas $code")
                return
            }
            val txt = c.inputStream.bufferedReader().readText()
            val prop = JSONObject(txt).getDouble("slideXProportion").toFloat()
            val dist = prop * pz.width * BotState.captchaScale
            val x0 = bmp.width * hd[0] / 100f
            val y0 = bmp.height * hd[1] / 100f
            handler.post { swipeHandle(x0, y0, dist) }
        } catch (e: Exception) {
            captchaFail("Solver captcha error: ${e.message}")
        }
    }

    private fun swipeHandle(x0: Float, y0: Float, dist: Float) {
        val p = Path().apply {
            moveTo(x0, y0)
            lineTo(x0 + dist * 0.8f, y0 + 2f)
            lineTo(x0 + dist, y0)
        }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 700))
            .build()
        BotState.status = "Solver captcha: geser ${dist.toInt()} px"
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                captchaSolving = false
                captchaNextTry = BotState.nowMs() + 2000
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                captchaSolving = false
                captchaNextTry = BotState.nowMs() + 1000
            }
        }, null)
        if (!ok) captchaFail("Solver captcha: gesture ditolak")
    }

    private fun vibrate() {
        val v = getSystemService(VIBRATOR_SERVICE) as? Vibrator
        v?.vibrate(VibrationEffect.createOneShot(600, VibrationEffect.DEFAULT_AMPLITUDE))
        try {
            val tg = ToneGenerator(AudioManager.STREAM_ALARM, 100)
            tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 800)
            handler.postDelayed({ tg.release() }, 1200)
        } catch (e: Exception) {
        }
    }
}
