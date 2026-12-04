package com.ucmixnet.app

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

/**
 * یک پروکسی SOCKS5 ساده روی آدرس و پورت تنظیم‌شده، پیش‌فرض 127.0.0.1:1080 (فقط CONNECT و بدون احراز هویت).
 * هر اتصال ورودی روی یکی از دو شبکه (وای‌فای یا سیم‌کارت) باز می‌شود؛
 * سوکت خروجی با network.bindSocket به همان شبکه قفل می‌شود، پس از VPN شما رد نمی‌شود.
 * UDP پشتیبانی نمی‌شود.
 */
class Socks5Server(private val host: String, private val port: Int, private val nm: NetworkManager) {

    private val pool = Executors.newCachedThreadPool(object : ThreadFactory {
        override fun newThread(r: Runnable): Thread {
            val t = Thread(r)
            t.isDaemon = true
            return t
        }
    })

    // همه سوکت‌های باز؛ هنگام توقف بسته می‌شوند
    private val open = ConcurrentHashMap.newKeySet<Socket>()

    @Volatile private var running = false
    private var server: ServerSocket? = null

    @Throws(IOException::class)
    fun start() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        // پیش‌فرض 127.0.0.1 است و از بیرون گوشی قابل دسترس نیست.
        // اگر کاربر 0.0.0.0 بدهد، از شبکه محلی (مثلاً هات‌اسپات) هم قابل دسترس می‌شود.
        ss.bind(InetSocketAddress(InetAddress.getByName(host), port), 256)
        server = ss
        running = true
        pool.execute {
            while (running) {
                try {
                    val c = ss.accept()
                    pool.execute { handle(c) }
                } catch (e: IOException) {
                    if (!running) break
                }
            }
        }
    }

    fun stop() {
        running = false
        try {
            server?.close()
        } catch (_: Exception) {
        }
        for (s in open) closeQuiet(s)
        open.clear()
        pool.shutdownNow()
    }

    private fun closeQuiet(s: Socket?) {
        try {
            s?.close()
        } catch (_: Exception) {
        }
    }

    private fun handle(client: Socket) {
        open.add(client)
        var remote: Socket? = null
        var link: Link? = null
        try {
            client.tcpNoDelay = true
            client.soTimeout = 15000 // فقط برای مرحله دست‌دهی
            val input = DataInputStream(client.getInputStream())
            val out = client.getOutputStream()

            // ---- مرحله ۱: انتخاب روش احراز هویت ----
            if (input.readUnsignedByte() != 5) return
            val nMethods = input.readUnsignedByte()
            val methods = ByteArray(nMethods)
            input.readFully(methods)
            if (!methods.contains(0.toByte())) {
                out.write(byteArrayOf(5, 0xFF.toByte()))
                out.flush()
                return
            }
            out.write(byteArrayOf(5, 0))
            out.flush()

            // ---- مرحله ۲: درخواست اتصال ----
            if (input.readUnsignedByte() != 5) return
            val cmd = input.readUnsignedByte()
            input.readUnsignedByte() // رزرو
            val atyp = input.readUnsignedByte()

            var dstHost = ""
            var literal: InetAddress? = null
            when (atyp) {
                1 -> {
                    val b = ByteArray(4)
                    input.readFully(b)
                    literal = InetAddress.getByAddress(b)
                }
                3 -> {
                    val len = input.readUnsignedByte()
                    val b = ByteArray(len)
                    input.readFully(b)
                    dstHost = String(b, Charsets.UTF_8)
                }
                4 -> {
                    val b = ByteArray(16)
                    input.readFully(b)
                    literal = InetAddress.getByAddress(b)
                }
                else -> {
                    reply(out, 8) // نوع آدرس پشتیبانی نمی‌شود
                    return
                }
            }
            val dstPort = input.readUnsignedShort()

            if (cmd != 1) {
                reply(out, 7) // فقط CONNECT
                return
            }

            // ---- مرحله ۳: اتصال به مقصد از طریق یکی از شبکه‌ها (با جایگزینی خودکار) ----
            val tried = HashSet<Kind>()
            var sock: Socket? = null
            while (sock == null) {
                val l = nm.pick(tried) ?: break
                tried.add(l.kind)
                nm.onOpen(l.kind)
                val s = connect(l, dstHost, literal, dstPort)
                if (s != null) {
                    sock = s
                    link = l
                } else {
                    nm.onClose(l.kind)
                }
            }
            if (sock == null || link == null) {
                reply(out, 4) // مقصد در دسترس نیست
                return
            }
            remote = sock
            open.add(sock)

            reply(out, 0)
            client.soTimeout = 0 // در مرحله انتقال داده زمان‌سنج نداریم
            relay(client, sock, link.kind)
        } catch (_: Exception) {
            // خطاهای معمول شبکه؛ نادیده گرفته می‌شوند
        } finally {
            link?.let { nm.onClose(it.kind) }
            closeQuiet(remote)
            closeQuiet(client)
            open.remove(client)
            if (remote != null) open.remove(remote)
        }
    }

    private fun connect(link: Link, host: String, literal: InetAddress?, port: Int): Socket? {
        val addrs: List<InetAddress> = try {
            if (literal != null) {
                listOf(literal)
            } else {
                // تبدیل نام دامنه به IP هم از طریق همان شبکه انجام می‌شود
                link.network.getAllByName(host).toList()
            }
        } catch (e: Exception) {
            return null
        }

        // اول IPv4 بعد IPv6؛ حداکثر ۴ آدرس را امتحان می‌کنیم
        val sorted = addrs.sortedBy { it is Inet6Address }.take(4)
        for (a in sorted) {
            val s = Socket()
            try {
                link.network.bindSocket(s)
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(a, port), 10000)
                return s
            } catch (e: Exception) {
                closeQuiet(s)
            }
        }
        return null
    }

    private fun reply(out: OutputStream, code: Int) {
        out.write(byteArrayOf(5, code.toByte(), 0, 1, 0, 0, 0, 0, 0, 0))
        out.flush()
    }

    /** انتقال دوطرفه داده بین کلاینت و مقصد */
    private fun relay(client: Socket, remote: Socket, kind: Kind) {
        val up = Thread {
            pipe(client.getInputStream(), remote.getOutputStream(), kind)
            try {
                remote.shutdownOutput()
            } catch (_: Exception) {
            }
        }
        up.isDaemon = true
        up.start()

        pipe(remote.getInputStream(), client.getOutputStream(), kind)
        try {
            client.shutdownOutput()
        } catch (_: Exception) {
        }
        try {
            up.join(30000)
        } catch (_: InterruptedException) {
        }
    }

    private fun pipe(i: InputStream, o: OutputStream, kind: Kind) {
        val buf = ByteArray(16384)
        try {
            while (true) {
                val n = i.read(buf)
                if (n < 0) break
                o.write(buf, 0, n)
                o.flush()
                nm.addBytes(kind, n.toLong())
            }
        } catch (_: IOException) {
        }
    }
}
