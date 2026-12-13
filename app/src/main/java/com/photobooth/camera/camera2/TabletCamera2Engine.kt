package com.photobooth.camera.camera2

import android.content.Context
import android.graphics.Bitmap
import android.os.BatteryManager
import android.util.Log
import com.photobooth.camera.CameraConnectionState
import com.photobooth.camera.CameraController
import com.photobooth.camera.CameraDescriptor
import com.photobooth.camera.CameraStrategy
import com.photobooth.core.PhotoboothLog.TAG
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Strategy C fallback: the tablet's own camera (front preferred) through Camera2. The camera device is only open
 * while live view is wanted or a photo is being taken: an idle booth keeps the sensor and the ISP off.
 */
class TabletCamera2Engine(context: Context) : CameraController {
    private val appContext = context.applicationContext
    private val source = Camera2Source(context, CameraSelector.TABLET_FRONT_PREFERRED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val openLock = Mutex()
    private var isOpen = false
    @Volatile private var liveViewWanted = true
    private val busy = AtomicInteger(0)

    private val _state = MutableStateFlow<CameraConnectionState>(CameraConnectionState.Disconnected)
    override val connectionState: StateFlow<CameraConnectionState> = _state.asStateFlow()
    override val liveViewFrameFlow: SharedFlow<Bitmap> = source.frames.asSharedFlow()
    override val liveViewRotationDegrees: StateFlow<Int> = source.rotationDegrees.asStateFlow()

    override suspend fun connect(): Result<Unit> = withContext(Dispatchers.Default) {
        _state.value = CameraConnectionState.Connecting("Tablet camera")
        runCatching {
            val opened = openLock.withLock { openLocked() }
            source.onLost = { _state.value = CameraConnectionState.Failed(it) }
            _state.value = CameraConnectionState.Connected(
                CameraDescriptor("Tablet ${opened.label}", CameraStrategy.TABLET_CAMERA, isFallback = true),
            )
            // Connected while nobody watches: release the sensor right away.
            applyWanted()
            Unit
        }.onFailure {
            Log.w(TAG, "TabletCamera2Engine: connect failed: ${it.message}")
            _state.value = CameraConnectionState.Failed(it.message ?: "Tablet camera unavailable")
        }
    }

    private suspend fun openLocked(): Camera2Source.OpenResult {
        val opened = source.open()
        isOpen = true
        return opened
    }

    override fun setLiveViewEnabled(enabled: Boolean) {
        liveViewWanted = enabled
        scope.launch { applyWanted() }
    }

    private suspend fun applyWanted() = openLock.withLock {
        if (_state.value !is CameraConnectionState.Connected) return@withLock
        val want = liveViewWanted || busy.get() > 0
        if (want && !isOpen) {
            runCatching { openLocked() }
                .onSuccess { Log.i(TAG, "TabletCamera2Engine: live view on") }
                .onFailure { _state.value = CameraConnectionState.Failed(it.message ?: "Tablet camera unavailable") }
        } else if (!want && isOpen) {
            source.close()
            isOpen = false
            Log.i(TAG, "TabletCamera2Engine: live view off (camera closed while idle)")
        }
    }

    /** Keeps the camera open for [block] even if nobody shows the live view. */
    private suspend fun <T> withOpenCamera(block: suspend () -> T): T {
        busy.incrementAndGet()
        try {
            applyWanted()
            return block()
        } finally {
            busy.decrementAndGet()
            scope.launch { applyWanted() }
        }
    }

    override suspend fun captureHighResPhoto(targetFile: File): Result<File> = withContext(Dispatchers.IO) {
        withOpenCamera {
            runCatching { source.captureJpeg(targetFile) }
                .onSuccess { Log.i(TAG, "TabletCamera2Engine: captured ${it.name} ${it.length()} bytes") }
                .onFailure { Log.w(TAG, "TabletCamera2Engine: capture failed: ${it.message}") }
        }
    }

    override suspend fun prepareCapture() = withOpenCamera { source.prepareStill() }

    override suspend fun readBatteryLevel(): String? {
        val percent = appContext.getSystemService(BatteryManager::class.java)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (percent in 0..100) "tablet $percent%" else null
    }

    override suspend fun disconnect() {
        openLock.withLock {
            source.close()
            isOpen = false
        }
        scope.cancel()
        _state.value = CameraConnectionState.Disconnected
    }
}
