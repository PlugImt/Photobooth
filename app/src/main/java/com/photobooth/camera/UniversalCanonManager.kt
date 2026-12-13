package com.photobooth.camera

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.photobooth.camera.camera2.Camera2Source
import com.photobooth.camera.camera2.TabletCamera2Engine
import com.photobooth.camera.ccapi.CanonCcapiEngine
import com.photobooth.camera.ccapi.CcapiDiscovery
import com.photobooth.camera.ptp.CanonUsbPtpEngine
import com.photobooth.camera.uvc.UvcPlusPtpEngine
import com.photobooth.core.DiagnosticLog
import com.photobooth.core.PhotoboothLog.TAG
import com.photobooth.data.settings.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Picks the best available camera strategy at runtime and keeps it connected:
 * UVC+PTP -> USB PTP -> CCAPI -> tablet camera (automatic fallback). While on the fallback it
 * rescans periodically and on USB attach, and upgrades as soon as a Canon camera shows up.
 */
@Singleton
class UniversalCanonManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
) : CameraController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val usbManager: UsbManager = context.getSystemService(UsbManager::class.java)
    private val discovery = CcapiDiscovery(context)

    private val _state = MutableStateFlow<CameraConnectionState>(CameraConnectionState.Disconnected)
    override val connectionState: StateFlow<CameraConnectionState> = _state.asStateFlow()

    private val _frames = MutableSharedFlow<Bitmap>(replay = 0, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val liveViewFrameFlow: SharedFlow<Bitmap> = _frames.asSharedFlow()

    private val _shutter = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val shutterEvents: SharedFlow<Unit> = _shutter.asSharedFlow()

    private val _rotation = MutableStateFlow(0)
    override val liveViewRotationDegrees: StateFlow<Int> = _rotation.asStateFlow()

    private val _activeStrategy = MutableStateFlow<CameraStrategy?>(null)
    val activeStrategy: StateFlow<CameraStrategy?> = _activeStrategy.asStateFlow()

    // Why no external camera is in use (null when none is plugged in or one is working); shown in the admin diagnostics.
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()
    @Volatile private var lastFailure: String? = null
    @Volatile private var lastIssue: CameraIssue? = null
    // An external camera was in use and went away (auto power off, flat battery, cable): said until one is back.
    @Volatile private var externalLost = false
    @Volatile private var lastScanSummary: String? = null
    @Volatile private var lastCcapiScan = 0L

    private val _fps = MutableStateFlow(0f)
    /** Live view frames per second actually delivered (0 while nobody watches). */
    val fps: StateFlow<Float> = _fps.asStateFlow()

    // Live view runs only while a screen draws it (a collector of liveViewFrameFlow) or a session is about to need it.
    private val prewarmUntil = MutableStateFlow(0L)
    @Volatile private var liveViewDemand = false
    private var demandJob: Job? = null

    @Volatile private var active: CameraController? = null
    @Volatile var forcedStrategy: CameraStrategy? = null
        private set

    private val lock = Any()
    private var supervisor: Job? = null
    private var rateJob: Job? = null
    private var forwardJob: Job? = null
    private var receiverRegistered = false
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val captureMutex = Mutex()
    private val permissionResults = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val deniedDevices = ConcurrentHashMap.newKeySet<String>()
    private val frameCount = AtomicInteger(0)

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    device?.let { permissionResults[it.deviceName]?.complete(granted) }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    DiagnosticLog.event("UniversalCanonManager: USB attached ${device?.describe()}")
                    device?.let { deniedDevices.remove(it.deviceName) }
                    wake.trySend(Unit)
                    // The camera service lists a new USB camera a moment after the attach broadcast.
                    scope.launch { repeat(3) { delay(2_500); wake.trySend(Unit) } }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    DiagnosticLog.event("UniversalCanonManager: USB detached ${device?.describe()}")
                    val current = active
                    if (device != null && current is UsbBackedCamera && current.usbDeviceName == device.deviceName) {
                        scope.launch { current.disconnect() }
                    }
                    wake.trySend(Unit)
                }
            }
        }
    }

    // ---- Lifecycle ---------------------------------------------------------------------------

    override suspend fun connect(): Result<Unit> {
        start()
        return Result.success(Unit)
    }

    override suspend fun disconnect() = stop()

    fun start() {
        synchronized(lock) {
            if (supervisor?.isActive == true) return
            registerReceiver()
            val previous = supervisor
            Log.i(TAG, "UniversalCanonManager: starting")
            supervisor = scope.launch {
                previous?.join()
                supervise()
            }
            rateJob?.cancel()
            rateJob = scope.launch { reportStreamingRate() }
            demandJob?.cancel()
            demandJob = scope.launch { followLiveViewDemand() }
        }
    }

    /** Keeps live view on for [durationMs] even with nothing on screen yet (a session is starting). */
    fun prewarmLiveView(durationMs: Long = PREWARM_MS) {
        prewarmUntil.value = SystemClock.elapsedRealtime() + durationMs
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun followLiveViewDemand() {
        combine(_frames.subscriptionCount, prewarmUntil) { subscribers, until -> subscribers to until }
            .mapLatest { (subscribers, until) ->
                val left = until - SystemClock.elapsedRealtime()
                if (subscribers > 0) return@mapLatest true
                if (left > 0) {
                    emitDemand(true)
                    delay(left)
                }
                // Short linger so moving between screens of a session does not restart the stream.
                delay(LIVE_VIEW_LINGER_MS)
                false
            }
            .collect { emitDemand(it) }
    }

    private fun emitDemand(wanted: Boolean) {
        if (liveViewDemand == wanted) return
        liveViewDemand = wanted
        Log.i(TAG, "UniversalCanonManager: live view ${if (wanted) "on" else "off (idle)"}")
        active?.setLiveViewEnabled(wanted)
    }

    fun stop() {
        synchronized(lock) {
            supervisor?.cancel()
            rateJob?.cancel()
            demandJob?.cancel()
            liveViewDemand = false
            unregisterReceiver()
            Log.i(TAG, "UniversalCanonManager: stopping")
        }
    }

    /** Pin a strategy (null = automatic). The current camera is dropped and selection reruns. */
    fun setForcedStrategy(strategy: CameraStrategy?) {
        forcedStrategy = strategy
        val current = active
        if (current != null) scope.launch { current.disconnect() }
        wake.trySend(Unit)
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(context, usbReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
    }

    private fun unregisterReceiver() {
        if (!receiverRegistered) return
        runCatching { context.unregisterReceiver(usbReceiver) }
        receiverRegistered = false
    }

    // ---- Supervision loop --------------------------------------------------------------------

    private enum class Trigger { LOST, WAKE, TICK }

    private suspend fun supervise() {
        var current: CameraController? = null
        try {
            while (currentCoroutineContext().isActive) {
                if (current == null) {
                    _state.value = CameraConnectionState.Connecting("Searching for cameras")
                    lastFailure = null
                    lastIssue = null
                    current = connectBest(allowFallback = true, scanCcapi = true)
                    if (current == null) {
                        _state.value = CameraConnectionState.Failed("No camera available")
                        delay(RETRY_DELAY_MS)
                        continue
                    }
                    activate(current)
                }
                when (awaitTrigger(current)) {
                    Trigger.LOST -> {
                        val strategy = _activeStrategy.value
                        DiagnosticLog.event("UniversalCanonManager: camera lost ($strategy): ${current.connectionState.value}, reselecting")
                        if (strategy != null && strategy != CameraStrategy.TABLET_CAMERA) {
                            externalLost = true
                            _notice.value = CameraIssue.LOST.action
                        }
                        deactivate(current)
                        current = null
                    }
                    Trigger.WAKE, Trigger.TICK -> {
                        if (current is TabletCamera2Engine) {
                            // USB listing is free; the CCAPI network probe (HTTP + SSDP multicast) keeps the Wi-Fi radio
                            // awake, so it runs at most once a minute.
                            val ccapiDue = SystemClock.elapsedRealtime() - lastCcapiScan > CCAPI_RESCAN_MS
                            val better = connectBest(allowFallback = false, scanCcapi = ccapiDue)
                            if (better != null) {
                                Log.i(TAG, "UniversalCanonManager: upgrading from tablet camera")
                                val old = current
                                activate(better)
                                old.disconnect()
                                current = better
                            }
                        }
                    }
                }
            }
        } finally {
            val last = current
            withContext(NonCancellable) {
                last?.let { deactivate(it) }
                _state.value = CameraConnectionState.Disconnected
            }
        }
    }

    private suspend fun awaitTrigger(current: CameraController): Trigger = merge(
        current.connectionState.filter { it !is CameraConnectionState.Connected }.map { Trigger.LOST },
        wake.receiveAsFlow().map { Trigger.WAKE },
        flow {
            if (current is TabletCamera2Engine) {
                while (true) {
                    delay(RESCAN_INTERVAL_MS)
                    emit(Trigger.TICK)
                }
            } else {
                awaitCancellation()
            }
        },
    ).first()

    private fun activate(engine: CameraController) {
        forwardJob?.cancel()
        active = engine
        forwardJob = scope.launch {
            launch { engine.liveViewFrameFlow.collect { frameCount.incrementAndGet(); _frames.tryEmit(it) } }
            launch { engine.liveViewRotationDegrees.collect { _rotation.value = it } }
            launch { engine.connectionState.collect { _state.value = it } }
        }
        val connected = engine.connectionState.value as? CameraConnectionState.Connected
        _activeStrategy.value = connected?.camera?.strategy
        if (connected != null && !connected.camera.isFallback) {
            externalLost = false
            _notice.value = null
        }
        engine.setLiveViewEnabled(liveViewDemand)
        DiagnosticLog.event("UniversalCanonManager: active = ${connected?.camera} liveView=$liveViewDemand")
    }

    private suspend fun deactivate(engine: CameraController) {
        if (active === engine) {
            forwardJob?.cancel()
            active = null
            _activeStrategy.value = null
        }
        runCatching { engine.disconnect() }
    }

    // ---- Strategy selection ------------------------------------------------------------------

    private suspend fun connectBest(allowFallback: Boolean, scanCcapi: Boolean): CameraController? {
        val forced = forcedStrategy
        fun allowed(s: CameraStrategy) = forced == null || forced == s

        val canon = if (allowed(CameraStrategy.USB_PTP) || allowed(CameraStrategy.UVC_PLUS_PTP)) findCanonUsbDevice() else null
        val summary = "scan usb=${canon?.describe() ?: "none"} usbDevices=${usbManager.deviceList.values.joinToString { it.describe() }} externalCameras=${Camera2Source.externalCameraIds(context)} forced=$forced"
        // The periodic rescan would repeat the same line every few seconds: only changes are worth a log line.
        if (summary != lastScanSummary) {
            lastScanSummary = summary
            DiagnosticLog.event("UniversalCanonManager: $summary")
        }
        val permitted = canon != null && ensureUsbPermission(canon)
        if (canon != null && !permitted) {
            lastIssue = CameraIssue.USB_PERMISSION
            lastFailure = "USB permission refused"
        }
        if (canon != null && permitted) {
            if (allowed(CameraStrategy.UVC_PLUS_PTP) && Camera2Source.hasExternalCamera(context)) {
                tryConnect(UvcPlusPtpEngine(context, usbManager, canon), "UVC_PLUS_PTP")?.let { return it }
            }
            if (allowed(CameraStrategy.USB_PTP)) {
                tryConnect(CanonUsbPtpEngine(context, usbManager, canon), "USB_PTP")?.let { return it }
            }
        }

        if (allowed(CameraStrategy.CCAPI) && (scanCcapi || forced == CameraStrategy.CCAPI)) {
            lastCcapiScan = SystemClock.elapsedRealtime()
            val saved = settings.settings.first()
            val endpoint = discovery.discover(saved.ccapiHost, saved.ccapiPort)
            if (endpoint != null) DiagnosticLog.event("UniversalCanonManager: scan ccapi=$endpoint") else Log.d(TAG, "UniversalCanonManager: scan ccapi=none")
            if (endpoint != null) {
                val engine = CanonCcapiEngine(context, endpoint.host, endpoint.port)
                tryConnect(engine, "CCAPI")?.let {
                    if (endpoint.host != saved.ccapiHost || endpoint.port != saved.ccapiPort) settings.setCcapi(endpoint.host, endpoint.port)
                    return it
                }
            }
        }

        _notice.value = diagnoseMissingCamera(canon)

        if (allowFallback) return tryConnect(TabletCamera2Engine(context), "TABLET_CAMERA")
        return null
    }

    private suspend fun tryConnect(engine: CameraController, label: String): CameraController? {
        val started = SystemClock.elapsedRealtime()
        val result = engine.connect()
        return if (result.isSuccess) {
            Log.i(TAG, "UniversalCanonManager: $label connected in ${SystemClock.elapsedRealtime() - started} ms")
            engine
        } else {
            lastFailure = result.exceptionOrNull()?.message
            issueOf(result.exceptionOrNull())?.let { lastIssue = it }
            DiagnosticLog.event("UniversalCanonManager: $label unavailable: $lastFailure (issue=${issueOf(result.exceptionOrNull())})")
            runCatching { engine.disconnect() }
            null
        }
    }

    private fun findCanonUsbDevice(): UsbDevice? =
        usbManager.deviceList.values.firstOrNull { it.vendorId == CANON_VENDOR_ID && hasPtpInterface(it) }

    /** Only real stills are accepted, so a camera that exposes just a video stream is reported rather than used. */
    private fun diagnoseMissingCamera(canonWithPtp: UsbDevice?): String? {
        val devices = usbManager.deviceList.values
        val text = when {
            canonWithPtp != null -> lastIssue?.action
                ?: "Appareil Canon détecté mais connexion photo impossible : débranchez/rebranchez le câble, éteignez/rallumez l'appareil. (${lastFailure ?: "raison inconnue"})"
            devices.any { it.vendorId == CANON_VENDOR_ID } -> CameraIssue.NO_PTP.action
            findUvcDevice() != null ->
                "Un appareil en mode webcam est branché : il ne fournit qu'un flux vidéo, pas de vraie photo. Il est ignoré."
            externalLost -> CameraIssue.LOST.action
            else -> null
        }
        if (text != null && text != _notice.value) DiagnosticLog.event("UniversalCanonManager: diagnostic -> $text")
        return text
    }

    private fun findUvcDevice(): UsbDevice? =
        usbManager.deviceList.values
            .filter { d -> (0 until d.interfaceCount).any { d.getInterface(it).let { i -> i.interfaceClass == android.hardware.usb.UsbConstants.USB_CLASS_VIDEO && i.interfaceSubclass == 2 } } }
            .sortedByDescending { it.vendorId == CANON_VENDOR_ID }
            .firstOrNull()

    private fun hasPtpInterface(device: UsbDevice): Boolean =
        (0 until device.interfaceCount).any {
            val c = device.getInterface(it).interfaceClass
            c == android.hardware.usb.UsbConstants.USB_CLASS_STILL_IMAGE || c == android.hardware.usb.UsbConstants.USB_CLASS_VENDOR_SPEC
        }

    private suspend fun ensureUsbPermission(device: UsbDevice): Boolean {
        if (usbManager.hasPermission(device)) return true
        if (device.deviceName in deniedDevices) return false
        val pending = CompletableDeferred<Boolean>()
        permissionResults[device.deviceName] = pending
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        val pi = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        Log.i(TAG, "UniversalCanonManager: requesting USB permission for ${device.describe()}")
        usbManager.requestPermission(device, pi)
        val granted = withTimeoutOrNull(PERMISSION_TIMEOUT_MS) { pending.await() } ?: false
        Log.i(TAG, "UniversalCanonManager: USB permission for ${device.describe()} granted=$granted")
        permissionResults.remove(device.deviceName)
        if (!granted) deniedDevices.add(device.deviceName)
        return granted
    }

    private fun UsbDevice.describe() = "$deviceName vid=0x${vendorId.toString(16)} pid=0x${productId.toString(16)} ${productName.orEmpty()}"

    // ---- Capture & telemetry -----------------------------------------------------------------

    override suspend fun captureHighResPhoto(targetFile: File): Result<File> {
        val engine = active ?: return Result.failure(IllegalStateException("No camera connected"))
        return captureMutex.withLock {
            coroutineScope {
                val forward = launch(start = CoroutineStart.UNDISPATCHED) { engine.shutterEvents.collect { _shutter.tryEmit(Unit) } }
                try {
                    engine.captureHighResPhoto(targetFile).also { r ->
                        val issue = issueOf(r.exceptionOrNull())
                        if (issue != null) {
                            DiagnosticLog.event("UniversalCanonManager: capture failed: ${r.exceptionOrNull()?.message} -> $issue")
                            _notice.value = issue.action
                        } else if (r.isSuccess && _notice.value == CameraIssue.SHUTTER_REFUSED.action) {
                            _notice.value = null
                        }
                    }
                } finally {
                    forward.cancel()
                }
            }
        }
    }

    override suspend fun prepareCapture() {
        active?.prepareCapture()
    }

    override suspend fun readBatteryLevel(): String? = active?.readBatteryLevel()

    override suspend fun deleteFromCamera(file: File): Boolean = active?.deleteFromCamera(file) ?: true

    private suspend fun reportStreamingRate() {
        var lastCount = frameCount.get()
        var lastTime = SystemClock.elapsedRealtime()
        while (true) {
            delay(FPS_LOG_INTERVAL_MS)
            val count = frameCount.get()
            val now = SystemClock.elapsedRealtime()
            val fps = (count - lastCount) * 1000f / (now - lastTime)
            lastCount = count
            lastTime = now
            _fps.value = fps
            if (fps > 0f) Log.i(TAG, "UniversalCanonManager: streaming %.1f fps via %s".format(fps, _activeStrategy.value))
        }
    }

    private companion object {
        const val ACTION_USB_PERMISSION = "com.photobooth.USB_PERMISSION"
        const val CANON_VENDOR_ID = 0x04A9
        const val RESCAN_INTERVAL_MS = 10_000L
        const val CCAPI_RESCAN_MS = 60_000L
        const val LIVE_VIEW_LINGER_MS = 4_000L
        const val PREWARM_MS = 20_000L
        const val RETRY_DELAY_MS = 3_000L
        const val PERMISSION_TIMEOUT_MS = 30_000L
        const val FPS_LOG_INTERVAL_MS = 5_000L
    }
}
