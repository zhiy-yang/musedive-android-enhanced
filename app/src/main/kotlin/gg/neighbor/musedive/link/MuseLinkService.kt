// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.link

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import gg.neighbor.musedive.AppStatus
import gg.neighbor.musedive.BuildConfig
import gg.neighbor.musedive.a11y.AccessibilityPhone
import gg.neighbor.musedive.a11y.AndroidClock
import gg.neighbor.musedive.core.command.OwnerPolicy
import gg.neighbor.musedive.core.command.PhoneDispatcher
import gg.neighbor.musedive.core.link.DefaultNetwork
import gg.neighbor.musedive.core.link.GadgetConnection
import gg.neighbor.musedive.core.link.GadgetTools
import gg.neighbor.musedive.core.link.LinkState
import gg.neighbor.musedive.cue.Notifications
import gg.neighbor.musedive.cue.WorkNotifier
import gg.neighbor.musedive.keepalive.KeepAlive
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.notify.MuseNotificationListener
import gg.neighbor.musedive.notify.NotificationPusher
import gg.neighbor.musedive.status.DeviceTelemetryProvider
import gg.neighbor.musedive.talk.TalkController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * Holds the gadget link to the owner's Muse while the owner has pressed Start: reconnection,
 * command dispatcher, talk controller, CPU/Wi-Fi locks, VPN-aware reconnects, heartbeat uploads,
 * and proactive WeChat/Douyin notification forwarding.
 */
class MuseLinkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val app by lazy { museDive }
    private lateinit var work: WorkNotifier
    private lateinit var dispatcher: PhoneDispatcher
    private lateinit var telemetry: DeviceTelemetryProvider
    private lateinit var pusher: NotificationPusher
    lateinit var talk: TalkController
        private set

    @Volatile private var connection: GadgetConnection? = null
    @Volatile private var connectedSinceElapsedMs: Long = 0L
    @Volatile private var reconnectCount: Int = 0
    @Volatile private var hasConnectedOnce: Boolean = false
    @Volatile private var lastVpnActive: Boolean? = null
    @Volatile private var vpnReconnectJob: Job? = null
    @Volatile private var lastLowBatteryAlertMs: Long = 0L
    @Volatile private var lastVpnDropAlertMs: Long = 0L

    private var cpuLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var linkJob: Job? = null
    private var notificationJob: Job? = null
    private val defaultNetwork = DefaultNetwork()

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (defaultNetwork.available(network.networkHandle)) connection?.networkChanged()
            else connection?.reconnectNow()
        }

        override fun onLost(network: Network) {
            scheduleVpnCheck(1_500L)
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            val prev = lastVpnActive
            if (prev != null && prev != vpn) {
                lastVpnActive = vpn
                scheduleVpnReconnect()
                scope.launch { uploadHeartbeat() }
            } else if (prev == null) {
                lastVpnActive = vpn
            }
        }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            scope.launch { uploadHeartbeat() }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("WakelockTimeout")
    override fun onCreate() {
        super.onCreate()
        work = WorkNotifier(this)
        telemetry = DeviceTelemetryProvider(this)
        pusher = NotificationPusher(this, scope, { connection?.session }, { connection?.record?.nodeId })
        dispatcher = PhoneDispatcher(
            phone = AccessibilityPhone(this) {
                telemetry.snapshot(connectedSinceElapsedMs, reconnectCount, dispatcher.commandLock.status().owner)
            },
            clock = AndroidClock,
            owner = ::ownerPolicy,
            museConnected = { connection?.session?.isRegistered == true },
            upload = ::upload,
            listener = work,
            trace = app.status.trace,
            notifications = app.notifications,
            operationLog = app.operationLog,
            uploadNamed = ::uploadNamed,
        )
        talk = TalkController(this, scope, { connection?.session }, { connection?.record?.nodeId }, work::replied)

        acquireKeepAliveLocks()
        app.screenKeeper.syncFromPrefs()
        MuseNotificationListener.onCaptured = { n -> pusher.enqueue(n) }

        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(stateReceiver, filter)
            }
        }

        // However the owner pauses (the Home switch, the notification, withdrawing consent), what runs stops at once.
        scope.launch {
            combine(app.prefs.policy, app.prefs.agreed) { policy, agreed -> policy.paused || !agreed }
                .distinctUntilChanged()
                .collect { paused -> if (paused) dispatcher.stopAll() }
        }
        scope.launch {
            while (isActive) {
                work.tick()
                delay(TICK_MS)
            }
        }
        // Periodic heartbeat upload + critical status alert checks.
        scope.launch {
            while (isActive) {
                uploadHeartbeat()
                delay(HEARTBEAT_MS)
            }
        }
        instance = this
        running.value = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> app.prefs.setPaused(true).also { dispatcher.stopAll() }
            ACTION_RESUME -> app.prefs.setPaused(false)
            ACTION_STOP_WORK -> {
                dispatcher.stopAll()
                work.stopped()
            }
            ACTION_QUIT -> {
                app.prefs.shouldRun = false
                KeepAlive.cancelRevive(this)
                stopSelf()
            }
            else -> {
                if (!promote(intent?.getBooleanExtra(EXTRA_MIC, false) == true)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                app.prefs.shouldRun = true
                followStatusInNotification()
                ensureLink()
                if (intent?.action == ACTION_TALK) talk.press()
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (app.prefs.shouldRun) {
            KeepAlive.scheduleRevive(this, 2_000L)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        instance = null
        running.value = false
        micReady.value = false
        MuseNotificationListener.onCaptured = null
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network) }
        runCatching { unregisterReceiver(stateReceiver) }
        releaseKeepAliveLocks()
        talk.shutdown()
        dispatcher.stopAll()
        scope.cancel()
        app.status.link.value = AppStatus.Link.Off
        getSystemService(NotificationManager::class.java).cancel(Notifications.ID_WORK)
        if (app.prefs.shouldRun) {
            KeepAlive.scheduleRevive(this, 3_000L)
        } else {
            app.screenKeeper.releaseAll()
        }
        super.onDestroy()
    }

    /** Starts the link again with a newly imported pairing. */
    fun restartLink() {
        val old = linkJob
        linkJob = scope.launch {
            old?.cancelAndJoin()
            linkLoop()
        }
    }

    private fun scheduleVpnCheck(delayMs: Long) {
        scope.launch {
            delay(delayMs)
            val snap = telemetry.snapshot(connectedSinceElapsedMs, reconnectCount, dispatcher.commandLock.status().owner)
            val prev = lastVpnActive
            lastVpnActive = snap.vpnActive
            if (prev != null && prev != snap.vpnActive) {
                scheduleVpnReconnect()
                if (!snap.vpnActive) {
                    val now = System.currentTimeMillis()
                    if (now - lastVpnDropAlertMs > ALERT_COOLDOWN_MS) {
                        lastVpnDropAlertMs = now
                        pusher.pushAlert("[手机状态告警] 检测到 VPN 已断开，网络=${snap.networkType}，电量=${snap.batteryPercent}%")
                    }
                }
            }
            uploadHeartbeat()
        }
    }

    private fun scheduleVpnReconnect() {
        vpnReconnectJob?.cancel()
        vpnReconnectJob = scope.launch {
            delay(1_500L)
            connection?.networkChanged()
        }
    }

    private suspend fun uploadHeartbeat() {
        val snap = telemetry.snapshot(connectedSinceElapsedMs, reconnectCount, dispatcher.commandLock.status().owner)
        lastVpnActive = snap.vpnActive
        app.status.telemetrySummary.value = buildString {
            append("${snap.batteryPercent}%")
            if (snap.charging) append("⚡")
            append(" | ")
            append(if (snap.screenOn) "亮屏" else "熄屏")
            if (snap.wakelockActive) append("(常亮)")
            append(" | VPN:${if (snap.vpnActive) "开" else "关"}")
            if (!snap.foregroundApp.isNullOrEmpty()) append(" | ${snap.foregroundApp}")
        }
        val session = connection?.session?.takeIf { it.isRegistered } ?: return
        val json = JsonObject(snap.toJsonMap()).toString()
        runCatching {
            session.uploadFile(
                "gadget-data/android-status.json",
                json.encodeToByteArray(),
                "android-status.json",
                "application/json",
            )
        }
        val now = System.currentTimeMillis()
        if (snap.batteryPercent in 1..15 && !snap.charging && now - lastLowBatteryAlertMs > ALERT_COOLDOWN_MS) {
            lastLowBatteryAlertMs = now
            pusher.pushAlert("[手机状态告警] 电量低 (${snap.batteryPercent}%)，未充电，请及时插电")
        }
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireKeepAliveLocks() {
        val pm = getSystemService(PowerManager::class.java)
        runCatching {
            cpuLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MuseDive:LinkCpuLock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        val wm = applicationContext.getSystemService(WifiManager::class.java)
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        runCatching {
            wifiLock = wm?.createWifiLock(mode, "MuseDive:LinkWifiLock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseKeepAliveLocks() {
        runCatching { if (cpuLock?.isHeld == true) cpuLock?.release() }
        cpuLock = null
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wifiLock = null
    }

    private fun followStatusInNotification() {
        if (notificationJob != null) return
        notificationJob = scope.launch {
            combine(app.status.link, app.prefs.policy, app.status.talk) { link, policy, phase -> Triple(link, policy.paused, phase) }
                .collect { (link, paused, phase) ->
                    getSystemService(NotificationManager::class.java)
                        .notify(Notifications.ID_LINK, Notifications.link(this@MuseLinkService, link, paused, phase))
                }
        }
    }

    private fun ensureLink() {
        if (linkJob?.isActive == true) return
        linkJob = scope.launch { linkLoop() }
    }

    private suspend fun linkLoop() {
        while (true) {
            val record = app.pairing.load()
            if (record == null) {
                app.status.link.value = AppStatus.Link.NotPaired
                if (app.pairing.paired.value) delay(LOAD_RETRY_MS) else app.pairing.paired.first { it }
                continue
            }
            val current = GadgetConnection(
                record = record,
                http = OkHttpMuseHttp(),
                sockets = OkHttpSockets(),
                appVersion = BuildConfig.VERSION_NAME,
                onInvoke = dispatcher::handle,
                onState = ::onLinkState,
                onRecordChanged = app.pairing::save,
            )
            connection = current
            try {
                current.run()
            } finally {
                connection = null
                connectedSinceElapsedMs = 0L
                dispatcher.museGone()
            }
            app.pairing.clear()
            app.status.link.value = AppStatus.Link.PairAgain
            app.pairing.paired.first { it }
        }
    }

    private fun onLinkState(state: LinkState) {
        val wasReady = app.status.link.value == AppStatus.Link.Ready
        app.status.link.value = when (state) {
            LinkState.Connected -> {
                if (!wasReady) {
                    if (hasConnectedOnce) reconnectCount++ else hasConnectedOnce = true
                    connectedSinceElapsedMs = SystemClock.elapsedRealtime()
                    pusher.onConnected()
                    scope.launch { uploadHeartbeat() }
                }
                AppStatus.Link.Ready
            }
            is LinkState.Retrying -> AppStatus.Link.Retrying(state.reason)
            else -> AppStatus.Link.Connecting
        }
        if (state != LinkState.Connected) {
            connectedSinceElapsedMs = 0L
            dispatcher.museGone()
        }
    }

    private fun ownerPolicy(): OwnerPolicy {
        val policy = app.prefs.policy.value
        val own = setOf(packageName) // patched build: block own package even in debug, so Muse cannot change these settings
        return policy.copy(paused = policy.paused || !app.prefs.agreed.value, blockedPackages = policy.blockedPackages + own)
    }

    private suspend fun upload(jpeg: ByteArray): String? {
        val path = GadgetTools.SCREEN_UPLOAD_PATH
        return uploadNamed(path, jpeg, "image/jpeg")
    }

    private suspend fun uploadNamed(path: String, bytes: ByteArray, mimeType: String): String? {
        val session = connection?.session ?: return null
        return if (session.uploadFile(path, bytes, path.substringAfterLast('/'), mimeType)) path else null
    }

    private fun promote(withMic: Boolean): Boolean {
        val notification = Notifications.link(this, app.status.link.value, app.prefs.policy.value.paused, app.status.talk.value)
        val micAllowed = withMic && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        return try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(Notifications.ID_LINK, notification)
            } else {
                val special = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                try {
                    startForeground(Notifications.ID_LINK, notification,
                        if (micAllowed) special or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else special)
                } catch (e: SecurityException) {
                    startForeground(Notifications.ID_LINK, notification, special)
                    return true
                }
            }
            if (micAllowed) micReady.value = true
            true
        } catch (e: IllegalStateException) {
            false
        }
    }

    companion object {
        const val ACTION_START = "gg.neighbor.musedive.START"
        const val ACTION_TALK = "gg.neighbor.musedive.TALK"
        const val ACTION_PAUSE = "gg.neighbor.musedive.PAUSE"
        const val ACTION_RESUME = "gg.neighbor.musedive.RESUME"
        const val ACTION_STOP_WORK = "gg.neighbor.musedive.STOP_WORK"
        const val ACTION_QUIT = "gg.neighbor.musedive.QUIT"
        private const val EXTRA_MIC = "microphone"
        private const val TICK_MS = 500L
        private const val LOAD_RETRY_MS = 5_000L
        private const val HEARTBEAT_MS = 60_000L
        private const val ALERT_COOLDOWN_MS = 15 * 60_000L

        val running = MutableStateFlow(false)
        val micReady = MutableStateFlow(false)
        @Volatile var instance: MuseLinkService? = null
            private set

        fun start(context: Context, withMicrophone: Boolean, talk: Boolean = false): Boolean {
            val intent = Intent(context, MuseLinkService::class.java)
                .setAction(if (talk) ACTION_TALK else ACTION_START)
                .putExtra(EXTRA_MIC, withMicrophone)
            return runCatching { context.startForegroundService(intent) }.isSuccess
        }

        fun pendingAction(context: Context, action: String): PendingIntent = PendingIntent.getService(
            context, action.hashCode(), Intent(context, MuseLinkService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        fun quit(context: Context) {
            context.startService(Intent(context, MuseLinkService::class.java).setAction(ACTION_QUIT))
        }
    }
}
