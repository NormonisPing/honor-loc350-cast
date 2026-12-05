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
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var standbyView: View
    private lateinit var statusText: TextView
    private var multicastLock: WifiManager.MulticastLock? = null
    private var dlnaServer: SimpleDlnaServer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        playerView = findViewById(R.id.player_view)
        standbyView = findViewById(R.id.standby_view)
        statusText = findViewById(R.id.status_text)

        try {
            // 1. 获取 Wi-Fi 组播锁
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("HonorCastMulticastLock")?.apply {
                setReferenceCounted(true)
                acquire()
            }

            // 2. 初始化播放器
            player = ExoPlayer.Builder(this).build().also {
                playerView.player = it
            }

            // 3. 启动轻量级原生 DLNA 服务
            val ip = getLocalIpAddress()
            if (ip == null) {
                statusText.text = "未检测到局域网 IP，请检查智慧屏网络连接"
            } else {
                dlnaServer = SimpleDlnaServer(
                    localIp = ip,
                    onPlayUrl = { url ->
                        runOnUiThread {
                            standbyView.visibility = View.GONE
                            playerView.visibility = View.VISIBLE
                            player?.apply {
                                setMediaItem(MediaItem.fromUri(url))
                                prepare()
                                play()
                            }
                        }
                    },
                    onAction = { action, value ->
                        runOnUiThread {
                            when (action) {
                                "PLAY" -> player?.play()
                                "PAUSE" -> player?.pause()
                                "SEEK" -> player?.seekTo(value)
                                "STOP" -> {
                                    player?.stop()
                                    playerView.visibility = View.GONE
                                    standbyView.visibility = View.VISIBLE
                                }
                            }
                        }
                    }
                ).also { it.start() }

                statusText.text = "DLNA 服务已就绪 · 本机 IP: $ip"
            }
        } catch (t: Throwable) {
            statusText.text = "初始化异常: ${t.javaClass.simpleName} - ${t.message}"
        }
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
        } catch (_: Throwable) {
            null
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (playerView.visibility == View.VISIBLE) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    player?.let { if (it.isPlaying) it.pause() else it.play() }
                    return true
                }
                KeyEvent.KEYCODE_BACK -> {
                    player?.stop()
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
        dlnaServer?.stop()
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (_: Throwable) {}
        player?.release()
    }
}
