package com.davidlang.cameracast

/** AVTransport SOAP to the one chosen renderer. */
internal class DlnaControl(
    private val renderer: DetectedDlna,
    private val network: android.net.Network? = null,
) {
    fun play(
        streamUrl: String,
        stillWanted: () -> Boolean = { true },
        currentRendererId: () -> String = { "" },
    ): Boolean {
        if (!stillWanted()) return false
        if (!setUri(streamUrl)) return false
        if (!stillWanted()) {
            stopIfStaleAllowed(currentRendererId)
            return false
        }
        val played = soap(
            "Play",
            "<InstanceID>0</InstanceID><Speed>1</Speed>",
        )
        if (!stillWanted()) {
            stopIfStaleAllowed(currentRendererId)
            return false
        }
        return played
    }

    private fun stopIfStaleAllowed(currentRendererId: () -> String) {
        if (dlnaStaleConnectMayStop(renderer.id, currentRendererId())) stop()
    }

    fun stop() {
        soap("Stop", "<InstanceID>0</InstanceID>")
    }

    private fun setUri(streamUrl: String): Boolean {
        val meta = didl(streamUrl)
        val body = "<InstanceID>0</InstanceID>" +
            "<CurrentURI>${dlnaXmlEscape(streamUrl)}</CurrentURI>" +
            "<CurrentURIMetaData>${dlnaXmlEscape(meta)}</CurrentURIMetaData>"
        return soap("SetAVTransportURI", body)
    }

    private fun soap(action: String, inner: String): Boolean {
        val url = dlnaParseUrl(renderer.controlUrl) ?: return false
        if (url.host != renderer.host) return false
        val envelope = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body>" +
            "<u:$action xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">" +
            inner +
            "</u:$action>" +
            "</s:Body></s:Envelope>"
        val reply = try {
            dlnaSocketHttp(
                url.host,
                url.port,
                "POST",
                url.path,
                envelope,
                mapOf(
                    "Content-Type" to "text/xml; charset=\"utf-8\"",
                    "SOAPACTION" to "\"urn:schemas-upnp-org:service:AVTransport:1#$action\"",
                ),
                network = network,
            )
        } catch (_: Exception) {
            return false
        }
        return reply.status in 200..299
    }

    private fun didl(streamUrl: String): String =
        "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
            "<item id=\"0\" parentID=\"-1\" restricted=\"1\">" +
            "<dc:title>Camera Cast</dc:title>" +
            "<upnp:class>object.item.videoItem</upnp:class>" +
            "<res protocolInfo=\"http-get:*:video/mpeg:DLNA.ORG_OP=00;DLNA.ORG_CI=0;" +
            "DLNA.ORG_FLAGS=01700000000000000000000000000000\">" +
            dlnaXmlEscape(streamUrl) +
            "</res></item></DIDL-Lite>"
}
