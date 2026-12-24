package com.davidlang.cameracast

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.OutputStream
import java.net.Inet4Address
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

    fun start(context: Context): Boolean {
        stop()
        val socket = try {
            ServerSocket(0)
        } catch (_: Exception) {
            return false
        }
        val host = lanIpv4(context) ?: return false.also { socket.close() }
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

/** True when this IPv4 is on the Wi-Fi LAN the TV can fetch. */
internal fun dlnaWifiLanAddress(
    onWifiNetwork: Boolean,
    ipv4: Boolean,
    loopback: Boolean,
    up: Boolean,
): Boolean = onWifiNetwork && ipv4 && !loopback && up

internal fun dlnaWifiNetwork(context: Context): Network? {
    return try {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        for (network in connectivity.allNetworks) {
            val caps = connectivity.getNetworkCapabilities(network) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return network
        }
        null
    } catch (_: Exception) {
        null
    }
}

internal fun lanIpv4(context: Context): String? {
    return try {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = dlnaWifiNetwork(context) ?: return null
        val link = connectivity.getLinkProperties(network) ?: return null
        var fallback: String? = null
        for (linkAddress in link.linkAddresses) {
            val addr = linkAddress.address
            val ipv4 = addr is Inet4Address
            val loopback = addr.isLoopbackAddress
            if (!dlnaWifiLanAddress(onWifiNetwork = true, ipv4 = ipv4, loopback = loopback, up = true)) {
                continue
            }
            val host = addr.hostAddress ?: continue
            if (addr.isSiteLocalAddress) return host
            if (fallback == null) fallback = host
        }
        fallback
    } catch (_: Exception) {
        null
    }
}
