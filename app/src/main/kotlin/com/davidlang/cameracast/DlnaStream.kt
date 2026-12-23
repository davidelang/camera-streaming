package com.davidlang.cameracast

import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/** One HTTP server on the phone. The chosen renderer fetches the live URL. */
internal class DlnaStreamServer {
    private var server: ServerSocket? = null
    private var accept: Thread? = null
    private val clients = CopyOnWriteArrayList<OutputStream>()
    @Volatile var fetched = false
        private set
    @Volatile var url: String = ""
        private set
    @Volatile private var running = false

    fun start(): Boolean {
        stop()
        val socket = try {
            ServerSocket(0)
        } catch (_: Exception) {
            return false
        }
        val host = lanIpv4() ?: return false.also { socket.close() }
        server = socket
        running = true
        fetched = false
        url = "http://$host:${socket.localPort}/live.ts"
        accept = Thread({ acceptLoop(socket) }, "CameraCastDlnaHttp").also { it.start() }
        return true
    }

    fun write(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val dead = ArrayList<OutputStream>()
        for (client in clients) {
            try {
                client.write(bytes)
                client.flush()
            } catch (_: Exception) {
                dead.add(client)
            }
        }
        clients.removeAll(dead.toSet())
    }

    fun stop() {
        running = false
        for (client in clients) {
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
        clients.clear()
        try {
            server?.close()
        } catch (_: Exception) {
        }
        server = null
        try {
            accept?.join(400)
        } catch (_: Exception) {
        }
        accept = null
        url = ""
        fetched = false
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running) {
            val client = try {
                socket.accept()
            } catch (_: Exception) {
                break
            }
            Thread({ serve(client) }, "CameraCastDlnaClient").start()
        }
    }

    private fun serve(client: Socket) {
        try {
            client.soTimeout = 4000
            val input = client.getInputStream()
            val buf = ByteArray(1024)
            val n = input.read(buf)
            if (n <= 0) {
                client.close()
                return
            }
            val request = String(buf, 0, n, Charsets.US_ASCII)
            if (!request.startsWith("GET ") && !request.startsWith("HEAD ")) {
                client.close()
                return
            }
            val headers = (
                "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: video/mpeg\r\n" +
                    "Connection: close\r\n" +
                    "Cache-Control: no-cache\r\n" +
                    "transferMode.dlna.org: Streaming\r\n" +
                    "contentFeatures.dlna.org: DLNA.ORG_OP=00;DLNA.ORG_CI=0;" +
                    "DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n" +
                    "\r\n"
                ).toByteArray(Charsets.US_ASCII)
            val out = client.getOutputStream()
            out.write(headers)
            out.flush()
            fetched = true
            if (request.startsWith("HEAD ")) {
                client.close()
                return
            }
            client.soTimeout = 0
            clients.add(out)
            while (running && clients.contains(out)) {
                try {
                    Thread.sleep(200)
                } catch (_: InterruptedException) {
                    break
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
    }
}

internal fun lanIpv4(): String? {
    return try {
        val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
        var fallback: String? = null
        while (ifaces.hasMoreElements()) {
            val iface = ifaces.nextElement()
            if (!iface.isUp || iface.isLoopback) continue
            val addrs = iface.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                val host = addr.hostAddress ?: continue
                if (addr.isSiteLocalAddress) return host
                if (fallback == null) fallback = host
            }
        }
        fallback
    } catch (_: Exception) {
        null
    }
}
