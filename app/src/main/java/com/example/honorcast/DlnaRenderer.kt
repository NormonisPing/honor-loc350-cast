package com.example.honorcast

import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class SimpleDlnaServer(
    private val localIp: String,
    private val deviceName: String = "荣耀智慧屏 LOK-350 投屏助手",
    private val httpPort: Int = 49152,
    private val onPlayUrl: (url: String) -> Unit,
    private val onAction: (action: String, value: Long) -> Unit
) {
    private val running = AtomicBoolean(false)
    private val udn = "uuid:${UUID.nameUUIDFromBytes("LOK-350-HONOR-CAST".toByteArray())}"
    private var serverSocket: ServerSocket? = null
    private var multicastSocket: MulticastSocket? = null

    @Volatile
    private var currentUri: String = ""
    @Volatile
    private var currentState: String = "STOPPED"

    fun start() {
        if (!running.compareAndSet(false, true)) return
        Thread { runHttpServer() }.start()
        Thread { runSsdpListener() }.start()
    }

    fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (_: Throwable) {}
        try { multicastSocket?.close() } catch (_: Throwable) {}
    }

    private fun runSsdpListener() {
        try {
            val group = InetAddress.getByName("239.255.255.250")
            val socket = MulticastSocket(1900).apply {
                reuseAddress = true
                joinGroup(group)
            }
            multicastSocket = socket

            val buffer = ByteArray(2048)
            while (running.get()) {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                val msg = String(packet.data, 0, packet.length, Charsets.UTF_8)
                if (msg.startsWith("M-SEARCH", ignoreCase = true)) {
                    val stLine = msg.lines().firstOrNull { it.startsWith("ST:", ignoreCase = true) } ?: ""
                    val st = stLine.substringAfter(":").trim()
                    if (st == "ssdp:all" ||
                        st.contains("rootdevice", ignoreCase = true) ||
                        st.contains("MediaRenderer", ignoreCase = true) ||
                        st.contains("AVTransport", ignoreCase = true)
                    ) {
                        val replySt = if (st == "ssdp:all") "urn:schemas-upnp-org:device:MediaRenderer:1" else st
                        val response = buildString {
                            append("HTTP/1.1 200 OK\r\n")
                            append("CACHE-CONTROL: max-age=1800\r\n")
                            append("EXT:\r\n")
                            append("LOCATION: http://$localIp:$httpPort/description.xml\r\n")
                            append("SERVER: Android/9 UPnP/1.0 HonorCast/1.0\r\n")
                            append("ST: $replySt\r\n")
                            append("USN: $udn::$replySt\r\n\r\n")
                        }.toByteArray(Charsets.UTF_8)
                        val replyPacket = DatagramPacket(response, response.size, packet.address, packet.port)
                        socket.send(replyPacket)
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun runHttpServer() {
        try {
            val server = ServerSocket(httpPort)
            serverSocket = server
            while (running.get()) {
                val client = server.accept()
                Thread { handleClient(client) }.start()
            }
        } catch (_: Throwable) {
        }
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 5000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            val headerBytes = ArrayList<Byte>()
            var b: Int
            var endSeq = 0
            while (input.read().also { b = it } != -1) {
                headerBytes.add(b.toByte())
                endSeq = when {
                    endSeq == 0 && b == 13 -> 1
                    endSeq == 1 && b == 10 -> 2
                    endSeq == 2 && b == 13 -> 3
                    endSeq == 3 && b == 10 -> 4
                    else -> 0
                }
                if (endSeq == 4) break
            }
            if (headerBytes.isEmpty()) return

            val headerText = String(headerBytes.toByteArray(), Charsets.UTF_8)
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull() ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0) ?: "GET"
            val path = parts.getOrNull(1) ?: "/"

            var contentLength = 0
            var soapAction = ""
            for (line in lines.drop(1)) {
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                } else if (line.startsWith("SOAPACTION:", ignoreCase = true)) {
                    soapAction = line.substringAfter(":").trim().replace("\"", "")
                }
            }

            val body = if (contentLength > 0) {
                val bodyBuf = ByteArray(contentLength)
                var readTotal = 0
                while (readTotal < contentLength) {
                    val n = input.read(bodyBuf, readTotal, contentLength - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                String(bodyBuf, 0, readTotal, Charsets.UTF_8)
            } else ""

            when {
                method == "GET" && path.contains("description.xml") -> sendXml(output, buildDescriptionXml())
                method == "GET" && path.contains("AVTransport.xml") -> sendXml(output, buildAvTransportScpd())
                method == "GET" && path.contains("RenderingControl.xml") -> sendXml(output, buildRenderingScpd())
                method == "POST" -> handleSoap(output, soapAction, body)
                else -> sendXml(output, "<ok/>")
            }
        } catch (_: Throwable) {
        } finally {
            try { socket.close() } catch (_: Throwable) {}
        }
    }

    private fun handleSoap(output: OutputStream, soapAction: String, body: String) {
        val actionName = soapAction.substringAfter("#")
        val responseBody = when (actionName) {
            "SetAVTransportURI" -> {
                val rawUrl = extractTag(body, "CurrentURI")
                    .replace("&amp;", "&")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
                if (rawUrl.isNotEmpty()) {
                    currentUri = rawUrl
                    currentState = "PLAYING"
                    onPlayUrl(rawUrl)
                }
                soapWrap("SetAVTransportURIResponse", "")
            }
            "Play" -> {
                currentState = "PLAYING"
                onAction("PLAY", 0L)
                soapWrap("PlayResponse", "")
            }
            "Pause" -> {
                currentState = "PAUSED_PLAYBACK"
                onAction("PAUSE", 0L)
                soapWrap("PauseResponse", "")
            }
            "Stop" -> {
                currentState = "STOPPED"
                onAction("STOP", 0L)
                soapWrap("StopResponse", "")
            }
            "Seek" -> {
                val target = extractTag(body, "Target")
                val p = target.split(":").map { it.toLongOrNull() ?: 0L }
                if (p.size == 3) {
                    val ms = (p[0] * 3600 + p[1] * 60 + p[2]) * 1000
                    onAction("SEEK", ms)
                }
                soapWrap("SeekResponse", "")
            }
            "GetTransportInfo" -> soapWrap(
                "GetTransportInfoResponse",
                "<CurrentTransportState>$currentState</CurrentTransportState><CurrentTransportStatus>OK</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed>"
            )
            "GetPositionInfo" -> soapWrap(
                "GetPositionInfoResponse",
                "<Track>1</Track><TrackDuration>00:00:00</TrackDuration><TrackMetaData></TrackMetaData><TrackURI>${escapeXml(currentUri)}</TrackURI><RelTime>00:00:00</RelTime><AbsTime>00:00:00</AbsTime><RelCount>0</RelCount><AbsCount>0</AbsCount>"
            )
            "GetMediaInfo" -> soapWrap(
                "GetMediaInfoResponse",
                "<NrTracks>1</NrTracks><MediaDuration>00:00:00</MediaDuration><CurrentURI>${escapeXml(currentUri)}</CurrentURI><CurrentURIMetaData></CurrentURIMetaData><NextURI></NextURI><NextURIMetaData></NextURIMetaData><PlayMedium>NETWORK</PlayMedium><RecordMedium>NOT_IMPLEMENTED</RecordMedium><WriteStatus>NOT_IMPLEMENTED</WriteStatus>"
            )
            else -> soapWrap("${actionName}Response", "")
        }
        sendXml(output, responseBody)
    }

    private fun extractTag(xml: String, tag: String): String {
        val regex = Regex("<(?:[a-zA-Z0-9_]+:)?$tag[^>]*>(.*?)</(?:[a-zA-Z0-9_]+:)?$tag>", RegexOption.DOT_MATCHES_ALL)
        return regex.find(xml)?.groupValues?.getOrNull(1)?.trim() ?: ""
    }

    private fun escapeXml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun soapWrap(actionResp: String, inner: String): String =
        """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:$actionResp xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">$inner</u:$actionResp>
  </s:Body>
</s:Envelope>"""

    private fun sendXml(output: OutputStream, xml: String) {
        val bytes = xml.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 200 OK\r\nContent-Type: text/xml; charset=\"utf-8\"\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        output.write(headers.toByteArray(Charsets.UTF_8))
        output.write(bytes)
        output.flush()
    }

    private fun buildDescriptionXml(): String = """<?xml version="1.0" encoding="utf-8"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <device>
    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
    <friendlyName>$deviceName</friendlyName>
    <manufacturer>HonorCast</manufacturer>
    <modelName>LOK-350</modelName>
    <UDN>$udn</UDN>
    <serviceList>
      <service>
        <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>
        <SCPDURL>/AVTransport.xml</SCPDURL>
        <controlURL>/AVTransport/control</controlURL>
        <eventSubURL>/AVTransport/event</eventSubURL>
      </service>
      <service>
        <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>
        <SCPDURL>/RenderingControl.xml</SCPDURL>
        <controlURL>/RenderingControl/control</controlURL>
        <eventSubURL>/RenderingControl/event</eventSubURL>
      </service>
    </serviceList>
  </device>
</root>"""

    private fun buildAvTransportScpd(): String = """<?xml version="1.0" encoding="utf-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>SetAVTransportURI</name></action>
    <action><name>Play</name></action>
    <action><name>Pause</name></action>
    <action><name>Stop</name></action>
    <action><name>Seek</name></action>
    <action><name>GetTransportInfo</name></action>
    <action><name>GetPositionInfo</name></action>
    <action><name>GetMediaInfo</name></action>
  </actionList>
</scpd>"""

    private fun buildRenderingScpd(): String = """<?xml version="1.0" encoding="utf-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>GetVolume</name></action>
    <action><name>SetVolume</name></action>
  </actionList>
</scpd>"""
}
