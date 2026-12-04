package com.ucmixnet.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** نوع شبکه */
enum class Kind { WIFI, CELL }

/** حالت کار: هر دو شبکه، فقط وای‌فای، فقط سیم‌کارت */
enum class Mode { BOTH, WIFI_ONLY, CELL_ONLY }

/** یک شبکه آماده برای استفاده */
class Link(val kind: Kind, val network: Network)

/**
 * مدیریت همزمان شبکه وای‌فای و شبکه سیم‌کارت.
 *
 * با requestNetwork از اندروید می‌خواهیم هر دو شبکه را زنده نگه دارد
 * (حتی وقتی وای‌فای وصل است، دیتای موبایل خاموش نشود).
 * سپس برای هر اتصال جدید، یکی از دو شبکه را انتخاب می‌کنیم.
 */
class NetworkManager(context: Context) {

    private val cm = context.applicationContext
        .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    @Volatile private var wifiNet: Network? = null
    @Volatile private var cellNet: Network? = null

    @Volatile var mode: Mode = Mode.BOTH

    // شمارنده‌ها به ترتیب Kind.ordinal: 0 = وای‌فای ، 1 = سیم‌کارت
    private val active = arrayOf(AtomicInteger(), AtomicInteger())   // اتصال‌های فعال فعلی
    private val total = arrayOf(AtomicLong(), AtomicLong())          // کل اتصال‌ها از شروع
    private val bytes = arrayOf(AtomicLong(), AtomicLong())          // کل بایت‌های عبوری
    private val rr = AtomicInteger()                                 // نوبت برای حالت تساوی

    private var wifiCb: ConnectivityManager.NetworkCallback? = null
    private var cellCb: ConnectivityManager.NetworkCallback? = null

    fun start() {
        wifiCb = request(NetworkCapabilities.TRANSPORT_WIFI, Kind.WIFI)
        cellCb = request(NetworkCapabilities.TRANSPORT_CELLULAR, Kind.CELL)
    }

    fun stop() {
        wifiCb?.let { safeUnregister(it) }
        cellCb?.let { safeUnregister(it) }
        wifiCb = null
        cellCb = null
        wifiNet = null
        cellNet = null
    }

    private fun safeUnregister(cb: ConnectivityManager.NetworkCallback) {
        try {
            cm.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    private fun request(transport: Int, kind: Kind): ConnectivityManager.NetworkCallback {
        // عمداً NET_CAPABILITY_VALIDATED نمی‌خواهیم؛ چون در بعضی شبکه‌ها تست اتصال
        // اندروید شکست می‌خورد ولی شبکه عملاً کار می‌کند.
        val req = NetworkRequest.Builder()
            .addTransportType(transport)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                setNet(kind, network)
            }

            override fun onLost(network: Network) {
                clearNet(kind, network)
            }
        }

        try {
            // این درخواست باعث می‌شود اندروید شبکه را (مخصوصاً سیم‌کارت) فعال نگه دارد
            cm.requestNetwork(req, cb)
        } catch (e: Exception) {
            // اگر دستگاه اجازه نداد، حداقل شبکه‌ها را رصد می‌کنیم
            try {
                cm.registerNetworkCallback(req, cb)
            } catch (_: Exception) {
            }
        }
        return cb
    }

    private fun setNet(kind: Kind, n: Network) {
        if (kind == Kind.WIFI) wifiNet = n else cellNet = n
    }

    private fun clearNet(kind: Kind, n: Network) {
        if (kind == Kind.WIFI) {
            if (wifiNet == n) wifiNet = null
        } else {
            if (cellNet == n) cellNet = null
        }
    }

    fun isUp(kind: Kind): Boolean = if (kind == Kind.WIFI) wifiNet != null else cellNet != null

    /**
     * انتخاب شبکه برای یک اتصال جدید.
     * روش: «کمترین اتصال فعال» — شبکه سریع‌تر زودتر اتصال‌هایش تمام می‌شود
     * و خودبه‌خود سهم بیشتری می‌گیرد. در حالت تساوی نوبتی عمل می‌کند.
     * [exclude]: شبکه‌هایی که قبلاً برای این اتصال شکست خورده‌اند.
     */
    fun pick(exclude: Set<Kind>): Link? {
        val m = mode
        val w = wifiNet
        val c = cellNet
        val wifi = if (m != Mode.CELL_ONLY && Kind.WIFI !in exclude && w != null) Link(Kind.WIFI, w) else null
        val cell = if (m != Mode.WIFI_ONLY && Kind.CELL !in exclude && c != null) Link(Kind.CELL, c) else null

        if (wifi != null && cell != null) {
            val a = active[0].get()
            val b = active[1].get()
            return when {
                a < b -> wifi
                b < a -> cell
                else -> if (rr.getAndIncrement() % 2 == 0) wifi else cell
            }
        }
        return wifi ?: cell
    }

    fun onOpen(kind: Kind) {
        active[kind.ordinal].incrementAndGet()
        total[kind.ordinal].incrementAndGet()
    }

    fun onClose(kind: Kind) {
        active[kind.ordinal].decrementAndGet()
    }

    fun addBytes(kind: Kind, n: Long) {
        bytes[kind.ordinal].addAndGet(n)
    }

    fun activeCount(kind: Kind): Int = active[kind.ordinal].get()
    fun totalCount(kind: Kind): Long = total[kind.ordinal].get()
    fun byteCount(kind: Kind): Long = bytes[kind.ordinal].get()
}
