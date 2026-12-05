package com.example.honorcast

import org.jupnp.model.types.UnsignedIntegerFourBytes
import org.jupnp.support.avtransport.AbstractAVTransportService
import org.jupnp.support.model.DeviceCapabilities
import org.jupnp.support.model.MediaInfo
import org.jupnp.support.model.PositionInfo
import org.jupnp.support.model.StorageMedium
import org.jupnp.support.model.TransportAction
import org.jupnp.support.model.TransportInfo
import org.jupnp.support.model.TransportSettings
import org.jupnp.support.model.TransportState

class CastAVTransportService(
    private val onPlayUrl: (url: String, title: String) -> Unit,
    private val onAction: (action: String, value: Long) -> Unit
) : AbstractAVTransportService() {

    private var currentUri: String = ""
    private var currentState: TransportState = TransportState.STOPPED

    override fun setAVTransportURI(
        instanceId: UnsignedIntegerFourBytes,
        currentURI: String,
        currentURIMetaData: String
    ) {
        this.currentUri = currentURI
        this.currentState = TransportState.PLAYING
        onPlayUrl(currentURI, "局域网投屏视频")
    }

    override fun play(instanceId: UnsignedIntegerFourBytes, speed: String) {
        currentState = TransportState.PLAYING
        onAction("PLAY", 0L)
    }

    override fun pause(instanceId: UnsignedIntegerFourBytes) {
        currentState = TransportState.PAUSED_PLAYBACK
        onAction("PAUSE", 0L)
    }

    override fun stop(instanceId: UnsignedIntegerFourBytes) {
        currentState = TransportState.STOPPED
        onAction("STOP", 0L)
    }

    override fun seek(instanceId: UnsignedIntegerFourBytes, unit: String, target: String) {
        val parts = target.split(":").map { it.toLongOrNull() ?: 0L }
        if (parts.size == 3) {
            val ms = (parts[0] * 3600 + parts[1] * 60 + parts[2]) * 1000
            onAction("SEEK", ms)
        }
    }

    override fun getCurrentTransportActions(instanceId: UnsignedIntegerFourBytes): Array<TransportAction> {
        return arrayOf(
            TransportAction.Play,
            TransportAction.Pause,
            TransportAction.Stop,
            TransportAction.Seek
        )
    }

    override fun getDeviceCapabilities(instanceId: UnsignedIntegerFourBytes): DeviceCapabilities {
        return DeviceCapabilities(arrayOf(StorageMedium.NETWORK))
    }

    override fun getMediaInfo(instanceId: UnsignedIntegerFourBytes): MediaInfo {
        return MediaInfo(currentUri, "")
    }

    override fun getPositionInfo(instanceId: UnsignedIntegerFourBytes): PositionInfo {
        return PositionInfo()
    }

    override fun getTransportInfo(instanceId: UnsignedIntegerFourBytes): TransportInfo {
        return TransportInfo(currentState)
    }

    override fun getTransportSettings(instanceId: UnsignedIntegerFourBytes): TransportSettings {
        return TransportSettings()
    }

    override fun next(instanceId: UnsignedIntegerFourBytes) {}
    override fun previous(instanceId: UnsignedIntegerFourBytes) {}
    override fun record(instanceId: UnsignedIntegerFourBytes) {}
    override fun setNextAVTransportURI(
        instanceId: UnsignedIntegerFourBytes,
        nextURI: String,
        nextURIMetaData: String
    ) {}
    override fun setPlayMode(instanceId: UnsignedIntegerFourBytes, newPlayMode: String) {}
    // override fun setPlayMode(instanceId: UnsignedIntegerFourBytes, newPlayMode: String) {}
    override fun setRecordQualityMode(instanceId: UnsignedIntegerFourBytes, newRecordQualityMode: String) {}
    override fun getCurrentInstanceIds(): Array<UnsignedIntegerFourBytes> {
        return arrayOf(UnsignedIntegerFourBytes(0))
    }
}
