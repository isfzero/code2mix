package com.ucmixnet.app

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/** نمایش یک کارت شبکه: نقطه رنگی، برچسب وضعیت و چهار آمار */
private class NetViews(
    val dot: View,
    val pill: TextView,
    val traffic: TextView,
    val speed: TextView,
    val active: TextView,
    val total: TextView
)

/** صفحه اصلی: شروع/توقف پروکسی، انتخاب حالت و نمایش وضعیت هر شبکه */
class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var tvStatus: TextView
    private lateinit var dotProxy: View
    private lateinit var etPort: EditText
    private lateinit var etHost: EditText
    private lateinit var btnToggle: Button
    private lateinit var btnCopy: Button
    private lateinit var btnReset: Button
    private lateinit var wifi: NetViews
    private lateinit var cell: NetViews

    // برای محاسبه سرعت (0 = وای‌فای، 1 = سیم‌کارت)
    private val lastBytes = longArrayOf(0, 0)
    private var lastTime = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences(ProxyService.PREFS, Context.MODE_PRIVATE)

        tvStatus = findViewById(R.id.tvStatus)
        dotProxy = findViewById(R.id.dotProxy)
        etPort = findViewById(R.id.etPort)
        etHost = findViewById(R.id.etHost)
        btnToggle = findViewById(R.id.btnToggle)
        btnCopy = findViewById(R.id.btnCopy)
        btnReset = findViewById(R.id.btnReset)

        wifi = NetViews(
            findViewById(R.id.dotWifi), findViewById(R.id.tvWifiState),
            findViewById(R.id.tvWifiTraffic), findViewById(R.id.tvWifiSpeed),
            findViewById(R.id.tvWifiActive), findViewById(R.id.tvWifiTotal)
        )
        cell = NetViews(
            findViewById(R.id.dotCell), findViewById(R.id.tvCellState),
            findViewById(R.id.tvCellTraffic), findViewById(R.id.tvCellSpeed),
            findViewById(R.id.tvCellActive), findViewById(R.id.tvCellTotal)
        )

        etPort.setText(prefs.getInt("port", 1080).toString())
        etHost.setText(prefs.getString("host", "127.0.0.1") ?: "127.0.0.1")

        btnToggle.setOnClickListener {
            if (ProxyService.running) {
                stopService(Intent(this, ProxyService::class.java))
            } else {
                val p = etPort.text.toString().toIntOrNull()
                if (p == null || p < 1024 || p > 65535) {
                    Toast.makeText(this, R.string.err_port, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val h = etHost.text.toString().trim()
                if (!ProxyService.isValidIpv4(h)) {
                    Toast.makeText(this, R.string.err_host, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                prefs.edit().putInt("port", p).putString("host", h).apply()
                askNotificationPermission()
                val i = Intent(this, ProxyService::class.java).setAction(ProxyService.ACTION_START)
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            }
            handler.postDelayed({ refresh() }, 400)
        }

        btnCopy.setOnClickListener {
            // اگر روی 0.0.0.0 گوش می‌دهیم، کلاینت‌های همین گوشی با 127.0.0.1 وصل می‌شوند
            val h = etHost.text.toString().trim().let {
                if (it == "0.0.0.0" || it.isEmpty()) "127.0.0.1" else it
            }
            val addr = h + ":" + (etPort.text.toString().toIntOrNull() ?: ProxyService.port)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("proxy", addr))
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
        }

        // کلیک روی تلگرام: باز کردن کانال در مرورگر یا برنامه تلگرام
        findViewById<View>(R.id.layoutTelegram).setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/uciranir")))
        }

        // بازگشت به مقدار پیش‌فرض 127.0.0.1:1080
        btnReset.setOnClickListener {
            etHost.setText("127.0.0.1")
            etPort.setText("1080")
            prefs.edit().putInt("port", 1080).putString("host", "127.0.0.1").apply()
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    private fun refresh() {
        val running = ProxyService.running
        val nm = ProxyService.manager

        // وضعیت پروکسی: سبز وقتی روشن است، قرمز وقتی خاموش است
        tvStatus.text = if (running) {
            getString(R.string.status_running, "${ProxyService.host}:${ProxyService.port}")
        } else {
            getString(R.string.status_stopped)
        }
        dotProxy.setBackgroundResource(if (running) R.drawable.bg_dot_green else R.drawable.bg_dot_red)

        btnToggle.setText(if (running) R.string.btn_stop else R.string.btn_start)
        btnToggle.setBackgroundResource(if (running) R.drawable.bg_button_danger else R.drawable.bg_button_primary)
        etPort.isEnabled = !running
        etHost.isEnabled = !running
        btnReset.isEnabled = !running

        val now = SystemClock.elapsedRealtime()
        val dt = (if (lastTime == 0L) 1000L else maxOf(1L, now - lastTime)) / 1000.0
        lastTime = now

        updateNet(Kind.WIFI, wifi, nm, dt)
        updateNet(Kind.CELL, cell, nm, dt)
    }

    /** وضعیت هر شبکه: اگر فعال باشد سبز، وگرنه قرمز */
    private fun updateNet(kind: Kind, v: NetViews, nm: NetworkManager?, dt: Double) {
        val up = nm?.isUp(kind) == true

        v.dot.setBackgroundResource(if (up) R.drawable.bg_dot_green else R.drawable.bg_dot_red)
        v.pill.setBackgroundResource(if (up) R.drawable.bg_pill_green else R.drawable.bg_pill_red)
        v.pill.setText(if (up) R.string.net_connected else R.string.net_disconnected)

        val i = kind.ordinal
        if (nm == null) {
            lastBytes[i] = 0
            v.traffic.text = "—"
            v.speed.text = "—"
            v.active.text = "0"
            v.total.text = "0"
            return
        }

        val cur = nm.byteCount(kind)
        val speed = if (cur >= lastBytes[i]) ((cur - lastBytes[i]) / dt).toLong() else 0L
        lastBytes[i] = cur

        v.traffic.text = fmt(cur)
        v.speed.text = fmt(speed) + "/s"
        v.active.text = nm.activeCount(kind).toString()
        v.total.text = nm.totalCount(kind).toString()
    }

    private fun fmt(b: Long): String {
        val v = b.toDouble()
        return when {
            v >= 1024.0 * 1024 * 1024 -> String.format(Locale.US, "%.2f GB", v / (1024.0 * 1024 * 1024))
            v >= 1024.0 * 1024 -> String.format(Locale.US, "%.2f MB", v / (1024.0 * 1024))
            v >= 1024.0 -> String.format(Locale.US, "%.1f KB", v / 1024.0)
            else -> "$b B"
        }
    }
}
