package com.example.honorcast

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import org.jupnp.DefaultUpnpServiceConfiguration
import org.jupnp.UpnpService
import org.jupnp.UpnpServiceImpl
import org.jupnp.binding.annotations.AnnotationLocalServiceBinder
import org.jupnp.model.DefaultServiceManager
import org.jupnp.model.meta.DeviceDetails
import org.jupnp.model.meta.DeviceIdentity
import org.jupnp.model.meta.LocalDevice
import org.jupnp.model.meta.LocalService
import org.jupnp.model.meta.ManufacturerDetails
import org.jupnp.model.meta.ModelDetails
import org.jupnp.model.types.UDADeviceType
import org.jupnp.model.types.UDN
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var player: ExoPlayer
    private lateinit var playerView: PlayerView
    private lateinit var standbyView: View
    private lateinit var statusText: TextView
    private lateinit var multicastLock: WifiManager.MulticastLock
    private var upnpService: UpnpService? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        playerView = findViewById(R.id.player_view)
        standbyView = findViewById(R.id.standby_view)
        statusText = findViewById(R.id.status_text)

        // 1. 获取 Wi-Fi 组播锁，避免电视过滤局域网 SSDP 发现包
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        multicastLock = wifi.createMulticastLock("HonorCastMulticastLock").apply {
            setReferenceCounted(true)
            acquire()
        }

        // 2. 初始化 Media3 ExoPlayer 播放器
        player = ExoPlayer.Builder(this).build()
        playerView.player = player

        // 3. 在后台线程直接启动 jUPnP 服务
        Thread {
            try {
                val service = UpnpServiceImpl(DefaultUpnpServiceConfiguration())
                service.startup()
                upnpService = service
                registerDlnaDevice(service)
                runOnUiThread {
                    val ip = getLocalIpAddress() ?: "未获取 IP"
                    statusText.text = "DLNA 服务已就绪 · 本机 IP: $ip"
                }
            } catch (e: Exception) {
                runOnUiThread {
                    statusText.text = "DLNA 启动失败: ${e.message}"
                }
            }
        }.start()
    }

    @Suppress("UNCHECKED_CAST")
    private fun registerDlnaDevice(service: UpnpService) {
        val avService = AnnotationLocalServiceBinder()
            .read(CastAVTransportService::class.java) as LocalService<CastAVTransportService>

        avService.manager = object : DefaultServiceManager<CastAVTransportService>(avService, null) {
            override fun createServiceInstance() = CastAVTransportService(
                onPlayUrl = { url, _ ->
                    runOnUiThread {
                        standbyView.visibility = View.GONE
                        playerView.visibility = View.VISIBLE
                        player.setMediaItem(MediaItem.fromUri(url))
                        player.prepare()
                        player.play()
                    }
                },
                onAction = { action, value ->
                    runOnUiThread {
                        when (action) {
                            "PLAY" -> player.play()
                            "PAUSE" -> player.pause()
                            "SEEK" -> player.seekTo(value)
                            "STOP" -> {
                                player.stop()
                                playerView.visibility = View.GONE
                                standbyView.visibility = View.VISIBLE
                            }
                        }
                    }
                }
            )
        }

        val identity = DeviceIdentity(UDN(UUID.nameUUIDFromBytes("LOK-350-CAST".toByteArray())))
        val details = DeviceDetails(
            "荣耀智慧屏 LOK-350 投屏助手",
            ManufacturerDetails("HonorCast"),
            ModelDetails("LOK-350", "HarmonyOS 1.0 Cast Receiver", "1.0")
        )
        val localDevice = LocalDevice(identity, UDADeviceType("MediaRenderer", 1), details, avService)
        service.registry.addDevice(localDevice)
    }

    private fun getLocalIpAddress(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.isLoopback || !iface.isUp) continue
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (playerView.visibility == View.VISIBLE) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (player.isPlaying) player.pause() else player.play()
                    return true
                }
                KeyEvent.KEYCODE_BACK -> {
                    player.stop()
                    playerView.visibility = View.GONE
                    standbyView.visibility = View.VISIBLE
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (multicastLock.isHeld) {
            multicastLock.release()
        }
        Thread {
            try {
                upnpService?.shutdown()
            } catch (_: Exception) {
            }
        }.start()
        player.release()
    }
}
