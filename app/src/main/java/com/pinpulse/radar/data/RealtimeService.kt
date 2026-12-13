package com.pinpulse.radar.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import android.util.Log
import com.google.gson.Gson
import com.pinpulse.radar.model.AlertMessage
import com.pinpulse.radar.model.FriendRequest
import com.pinpulse.radar.model.Group
import com.pinpulse.radar.model.LocationPacket
import com.pinpulse.radar.model.User
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

data class RelayStatus(
    val state: String = "CONNECTING", // "CONNECTED", "CONNECTING", "DISCONNECTED"
    val brokerUrl: String = "",
    val lastError: String = "",
    val lastConnectedAt: Long = 0L,
    val lastPacketReceivedAt: Long = 0L,
    val packetsReceived: Long = 0L,
    val subscribedCount: Int = 0
)

class RealtimeService private constructor(private val context: Context) {

    companion object {
        private const val TAG = "RealtimeService"
        // All fallback endpoints point to the exact same EMQX cluster over alternate ports/transports
        // (1883 raw TCP -> 8883 TLS -> 8083 WS -> 8084 WSS) so port-blocked networks never split-brain!
        private val BROKER_URLS = listOf(
            "tcp://broker.emqx.io:1883",
            "ssl://broker.emqx.io:8883",
            "ws://broker.emqx.io:8083/mqtt",
            "wss://broker.emqx.io:8084/mqtt"
        )
        private const val PAHO_ACTION_TIMEOUT_MS = 6_000L
        private const val SUBSCRIBE_CHUNK_SIZE = 12
        private const val STALE_SOCKET_THRESHOLD_MS = 10 * 60_000L
        private const val REGISTRY_REPUBLISH_INTERVAL_MS = 6 * 3600_000L
        private const val PENDING_RING_TTL_MS = 45_000L

        @Volatile
        private var INSTANCE: RealtimeService? = null

        fun getInstance(context: Context): RealtimeService {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: RealtimeService(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()
    private val reconnectLoopLock = Any()
    private val sleepLock = Any()
    private val isConnecting = AtomicBoolean(false)

    @Volatile
    private var reconnectJob: Job? = null

    @Volatile
    private var idleSleepJob: Job? = null

    @Volatile
    private var isAppInForeground: Boolean = false

    @Volatile
    private var isDozeSleeping: Boolean = false

    @Volatile
    private var wakeUntilRealtime: Long = 0L

    @Volatile
    private var client: MqttAsyncClient? = null

    @Volatile
    private var lastRegistryHash: String = ""

    @Volatile
    private var lastRegistryPublishedAtRealtime: Long = 0L
    // Desired extra dynamic subscriptions requested by callers (friends, groups, backup, etc.)
    private val desiredTopics = LinkedHashSet<String>()
    // Topics confirmed subscribed on the currently active MqttClient session
    private val subscribedTopics = mutableSetOf<String>()

    @Volatile
    private var currentUser: User? = null

    @Volatile
    private var connectedUserId: String = ""

    @Volatile
    private var connectedFriendCode: String = ""

    @Volatile
    private var lastConnectedRealtime: Long = 0L

    @Volatile
    private var lastMessageReceivedRealtime: Long = 0L

    @Volatile
    private var lastConnectFailedRealtime: Long = 0L

    @Volatile
    private var consecutiveFailures: Int = 0

    private val _relayStatus = MutableStateFlow(RelayStatus())
    val relayStatus: StateFlow<RelayStatus> = _relayStatus.asStateFlow()

    private val _locationUpdates = MutableSharedFlow<LocationPacket>(extraBufferCapacity = 64)
    val locationUpdates: SharedFlow<LocationPacket> = _locationUpdates.asSharedFlow()

    private val _alerts = MutableSharedFlow<AlertMessage>(extraBufferCapacity = 32)
    val alerts: SharedFlow<AlertMessage> = _alerts.asSharedFlow()

    private val _friendRequests = MutableSharedFlow<FriendRequest>(replay = 10, extraBufferCapacity = 32)
    val friendRequests: SharedFlow<FriendRequest> = _friendRequests.asSharedFlow()

    private val registeredUsersMap = java.util.concurrent.ConcurrentHashMap<String, User>()
    private val _registeredUsers = MutableStateFlow<Map<String, User>>(emptyMap())
    val registeredUsers: StateFlow<Map<String, User>> = _registeredUsers.asStateFlow()

    private val _groupUpdates = MutableSharedFlow<Group>(extraBufferCapacity = 32)
    val groupUpdates: SharedFlow<Group> = _groupUpdates.asSharedFlow()

    private val _rawMessages = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 64)
    val rawMessages: SharedFlow<Pair<String, String>> = _rawMessages.asSharedFlow()

    private val ringDedupLock = Any()
    private val handledRingIds = LinkedHashSet<String>()
    private val handledSosAlertIds = LinkedHashSet<String>()

    @Volatile
    private var lastIncomingRingTime: Long = 0L

    @Volatile
    private var lastStopRingTime: Long = 0L

    @Volatile
    private var lastStopAlertEmittedTime: Long = 0L

    init {
        registerNetworkMonitor()
    }

    private fun pruneBoundedSet(set: LinkedHashSet<String>, maxEntries: Int = 200) {
        while (set.size > maxEntries) {
            val first = set.firstOrNull() ?: break
            set.remove(first)
        }
    }

    private fun registerNetworkMonitor() {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (isDozeSleeping && !isAppInForeground) return
                    val user = currentUser ?: AppPreferences(context).loadCurrentUser()
                    if (user != null) {
                        Log.d(TAG, "Network available — ensuring MQTT connection is active")
                        ensureConnected(user, resetBackoff = true)
                    }
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register network callback: ${e.message}")
        }
    }

    fun isConnected(): Boolean = client?.isConnected == true

    fun isInDozeSleep(): Boolean = isDozeSleeping

    fun setAppForeground(inForeground: Boolean) {
        isAppInForeground = inForeground
        if (inForeground) {
            synchronized(sleepLock) {
                idleSleepJob?.cancel()
                idleSleepJob = null
            }
            isDozeSleeping = false
            onAppResumed(currentUser ?: AppPreferences(context).loadCurrentUser())
        } else {
            scheduleIdleDozeSleepCheck()
        }
    }

    fun wakeForLiveSession(durationMs: Long = 90_000L) {
        val targetUntil = SystemClock.elapsedRealtime() + durationMs
        if (targetUntil > wakeUntilRealtime) {
            wakeUntilRealtime = targetUntil
        }
        synchronized(sleepLock) {
            idleSleepJob?.cancel()
            idleSleepJob = null
        }
        isDozeSleeping = false
        val u = currentUser ?: AppPreferences(context).loadCurrentUser()
        if (u != null) {
            ensureConnected(u, resetBackoff = true, allowWakeFromDoze = true)
        }
        if (!isAppInForeground) {
            scheduleIdleDozeSleepCheck(delayMs = durationMs + 10_000L)
        }
    }

    fun scheduleIdleDozeSleepCheck(delayMs: Long? = null) {
        val prefs = AppPreferences(context)
        if (!prefs.isFcmWakeRelayEnabled() || prefs.getFcmToken().isBlank()) return
        val effectiveDelay = (delayMs ?: prefs.getMqttSleepIdleMs()).coerceIn(15_000L, 1_800_000L)
        synchronized(sleepLock) {
            idleSleepJob?.cancel()
            idleSleepJob = scope.launch {
                delay(effectiveDelay)
                enterDozeSleepIfEligible()
            }
        }
    }

    private fun enterDozeSleepIfEligible() {
        if (isAppInForeground) return
        val prefs = AppPreferences(context)
        if (!prefs.isFcmWakeRelayEnabled() || prefs.getFcmToken().isBlank()) return
        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed < wakeUntilRealtime) {
            scheduleIdleDozeSleepCheck(delayMs = (wakeUntilRealtime - nowElapsed) + 5_000L)
            return
        }
        if (com.pinpulse.radar.util.SirenHelper.isCurrentlyPlaying()) {
            scheduleIdleDozeSleepCheck(delayMs = 60_000L)
            return
        }
        if (com.pinpulse.radar.service.LocationTrackingService.isLiveActiveMode()) {
            scheduleIdleDozeSleepCheck(delayMs = 60_000L)
            return
        }

        Log.i(TAG, "Entering FCM Push Doze-Sleep: pausing idle MQTT socket to maximize battery")
        isDozeSleeping = true
        synchronized(reconnectLoopLock) {
            reconnectJob?.cancel()
            reconnectJob = null
        }
        scope.launch {
            connectMutex.withLock {
                if (isDozeSleeping && !isAppInForeground) {
                    closeStaleClientLocked()
                    _relayStatus.value = _relayStatus.value.copy(
                        state = "DOZE_SLEEP",
                        lastError = "",
                        subscribedCount = 0
                    )
                }
            }
        }
    }

    fun connect(user: User) {
        isDozeSleeping = false
        currentUser = user
        startOrKickReconnectLoop(user, forceResubscribe = true, forceResetClient = false, resetBackoff = true)
    }

    fun forceReconnect(user: User? = currentUser) {
        isDozeSleeping = false
        val targetUser = user ?: currentUser ?: AppPreferences(context).loadCurrentUser() ?: return
        currentUser = targetUser
        Log.d(TAG, "Force-reconnecting MQTT relay for ${targetUser.id}")
        startOrKickReconnectLoop(targetUser, forceResubscribe = true, forceResetClient = true, resetBackoff = true)
    }

    fun onAppResumed(user: User? = currentUser) {
        isDozeSleeping = false
        val targetUser = user ?: currentUser ?: AppPreferences(context).loadCurrentUser() ?: return
        currentUser = targetUser
        val activeClient = client
        val nowElapsed = SystemClock.elapsedRealtime()
        if (activeClient?.isConnected != true) {
            ensureConnected(targetUser, resetBackoff = true, allowWakeFromDoze = true)
            return
        }
        val sinceConnected = if (lastConnectedRealtime > 0L) nowElapsed - lastConnectedRealtime else 0L
        val sinceLastMsg = if (lastMessageReceivedRealtime > 0L) nowElapsed - lastMessageReceivedRealtime else sinceConnected
        val missingCore = synchronized(subscribedTopics) {
            (targetUser.id.isNotBlank() && !subscribedTopics.contains("pinpulse/v1/user/${targetUser.id}/status")) ||
                (targetUser.id.isNotBlank() && !subscribedTopics.contains("pinpulse/v1/ring/${targetUser.id}"))
        }
        if (sinceConnected > STALE_SOCKET_THRESHOLD_MS && sinceLastMsg > STALE_SOCKET_THRESHOLD_MS) {
            Log.w(TAG, "App resumed with silent MQTT socket (${sinceLastMsg}ms since last packet) — refreshing connection")
            forceReconnect(targetUser)
        } else if (missingCore) {
            startOrKickReconnectLoop(targetUser, forceResubscribe = true, forceResetClient = false, resetBackoff = true)
        } else {
            // Ensure any newly desired friend/group topics are subscribed on the active session
            val missingDesired = synchronized(desiredTopics) {
                synchronized(subscribedTopics) {
                    desiredTopics.filterNot { subscribedTopics.contains(it) }
                }
            }
            if (missingDesired.isNotEmpty()) {
                subscribeBatch(missingDesired, qos = 1)
            }
        }
    }

    fun disconnect() {
        currentUser = null
        connectedUserId = ""
        connectedFriendCode = ""
        consecutiveFailures = 0
        isDozeSleeping = false
        synchronized(sleepLock) {
            idleSleepJob?.cancel()
            idleSleepJob = null
        }
        synchronized(reconnectLoopLock) {
            reconnectJob?.cancel()
            reconnectJob = null
        }
        synchronized(desiredTopics) {
            desiredTopics.clear()
        }
        synchronized(subscribedTopics) {
            subscribedTopics.clear()
        }
        _relayStatus.value = RelayStatus(state = "DISCONNECTED", lastError = "Signed out")
        scope.launch {
            connectMutex.withLock {
                closeStaleClientLocked()
            }
        }
    }

    fun ensureConnected(user: User? = currentUser, resetBackoff: Boolean = false, allowWakeFromDoze: Boolean = false) {
        if (isDozeSleeping && !allowWakeFromDoze) return
        if (allowWakeFromDoze) {
            isDozeSleeping = false
        }
        val targetUser = user ?: currentUser ?: AppPreferences(context).loadCurrentUser() ?: return
        currentUser = targetUser
        val activeClient = client
        val isActiveConnected = activeClient?.isConnected == true
        val identityChanged = isActiveConnected && (
            connectedUserId != targetUser.id ||
            !connectedFriendCode.equals(targetUser.friendCode.trim(), ignoreCase = true)
        )
        val hasCoreSubs = isActiveConnected && synchronized(subscribedTopics) {
            (targetUser.id.isBlank() || subscribedTopics.contains("pinpulse/v1/user/${targetUser.id}/status")) &&
                (targetUser.id.isBlank() || subscribedTopics.contains("pinpulse/v1/ring/${targetUser.id}"))
        }
        if (isActiveConnected && !identityChanged && hasCoreSubs) return
        startOrKickReconnectLoop(
            user = targetUser,
            forceResubscribe = identityChanged || !hasCoreSubs,
            forceResetClient = false,
            resetBackoff = resetBackoff || identityChanged
        )
    }

    private fun startOrKickReconnectLoop(
        user: User,
        forceResubscribe: Boolean,
        forceResetClient: Boolean,
        resetBackoff: Boolean
    ) {
        synchronized(reconnectLoopLock) {
            val existingJob = reconnectJob
            if (existingJob?.isActive == true) {
                if (!resetBackoff && !forceResetClient && !forceResubscribe) {
                    return
                }
                if (isConnecting.get() && !forceResetClient) {
                    // Already actively dialing right now; avoid interrupting mid-handshake
                    return
                }
                existingJob.cancel()
            }
            if (resetBackoff) {
                consecutiveFailures = 0
            }
            reconnectJob = scope.launch {
                var nextForceResub = forceResubscribe
                var nextForceReset = forceResetClient
                while (isActive) {
                    val activeUser = currentUser ?: AppPreferences(context).loadCurrentUser() ?: break
                    val ok = connectMutex.withLock {
                        connectInternalLocked(
                            user = activeUser,
                            forceResubscribe = nextForceResub,
                            forceResetClient = nextForceReset
                        )
                    }
                    nextForceResub = false
                    nextForceReset = false
                    if (ok) {
                        consecutiveFailures = 0
                        break
                    }
                    consecutiveFailures = (consecutiveFailures + 1).coerceAtMost(6)
                    lastConnectFailedRealtime = SystemClock.elapsedRealtime()
                    val backoffMs = (2_000L shl (consecutiveFailures - 1).coerceAtMost(3)).coerceAtMost(15_000L)
                    Log.w(TAG, "MQTT reconnect attempt #$consecutiveFailures failed — retrying in ${backoffMs}ms")
                    delay(backoffMs)
                }
            }
        }
    }

    private fun handleBrokenSocket(brokenClient: MqttAsyncClient, reason: String) {
        if (client !== brokenClient) return
        Log.w(TAG, "Detected broken MQTT socket ($reason) — closing and scheduling reconnect")
        synchronized(subscribedTopics) {
            subscribedTopics.clear()
        }
        _relayStatus.value = _relayStatus.value.copy(
            state = "DISCONNECTED",
            lastError = reason.take(120),
            subscribedCount = 0
        )
        scope.launch {
            connectMutex.withLock {
                if (client === brokenClient) {
                    closeStaleClientLocked()
                }
            }
            if (isDozeSleeping && !isAppInForeground) return@launch
            val activeUser = currentUser ?: AppPreferences(context).loadCurrentUser()
            if (activeUser != null) {
                startOrKickReconnectLoop(activeUser, forceResubscribe = true, forceResetClient = false, resetBackoff = false)
            }
        }
    }

    private fun connectInternalLocked(
        user: User,
        forceResubscribe: Boolean,
        forceResetClient: Boolean = false
    ): Boolean {
        isConnecting.set(true)
        try {
            currentUser = user
            val existing = client
            if (!forceResetClient && existing?.isConnected == true) {
                val identityChanged = connectedUserId != user.id ||
                    !connectedFriendCode.equals(user.friendCode.trim(), ignoreCase = true)
                val missingCore = synchronized(subscribedTopics) {
                    (user.id.isNotBlank() && !subscribedTopics.contains("pinpulse/v1/user/${user.id}/status")) ||
                        (user.id.isNotBlank() && !subscribedTopics.contains("pinpulse/v1/ring/${user.id}"))
                }
                if (forceResubscribe || identityChanged || missingCore) {
                    connectedUserId = user.id
                    connectedFriendCode = user.friendCode.trim()
                    val subOk = resubscribeUserChannelsLocked(existing, user)
                    if (!subOk || !existing.isConnected) {
                        Log.w(TAG, "Resubscribe failed on existing MQTT client — forcing clean reconnect")
                        closeStaleClientLocked()
                    } else {
                        _relayStatus.value = _relayStatus.value.copy(
                            state = "CONNECTED",
                            brokerUrl = existing.serverURI ?: _relayStatus.value.brokerUrl,
                            lastError = "",
                            subscribedCount = synchronized(subscribedTopics) { subscribedTopics.size }
                        )
                        return true
                    }
                } else {
                    _relayStatus.value = _relayStatus.value.copy(
                        state = "CONNECTED",
                        brokerUrl = existing.serverURI ?: _relayStatus.value.brokerUrl,
                        lastError = "",
                        subscribedCount = synchronized(subscribedTopics) { subscribedTopics.size }
                    )
                    return true
                }
            }

            closeStaleClientLocked()
            _relayStatus.value = _relayStatus.value.copy(state = "CONNECTING")

            val attemptErrors = mutableListOf<String>()
            for (brokerUrl in BROKER_URLS) {
                var newClient: MqttAsyncClient? = null
                try {
                    val suffix = java.util.UUID.randomUUID().toString().replace("-", "").take(6)
                    val clientId = "pinpulse_${user.id}_$suffix"
                    // Use Doze-compatible AndroidAlarmPingSender so pings survive deep sleep with ZERO permanent wakelock!
                    newClient = MqttAsyncClient(
                        brokerUrl,
                        clientId,
                        MemoryPersistence(),
                        AndroidAlarmPingSender(context)
                    )
                    newClient.setCallback(createMqttCallback(user, newClient))

                    val options = buildConnectOptions(user, brokerUrl)
                    newClient.connect(options).waitForCompletion(PAHO_ACTION_TIMEOUT_MS)
                    client = newClient
                    connectedUserId = user.id
                    connectedFriendCode = user.friendCode.trim()
                    lastConnectedRealtime = SystemClock.elapsedRealtime()
                    Log.d(TAG, "MQTT Connected to EMQX endpoint: $brokerUrl")

                    val subOk = resubscribeUserChannelsLocked(newClient, user)
                    if (!subOk || !newClient.isConnected) {
                        throw IllegalStateException("Subscription failed on $brokerUrl")
                    }

                    val subCount = synchronized(subscribedTopics) { subscribedTopics.size }
                    _relayStatus.value = _relayStatus.value.copy(
                        state = "CONNECTED",
                        brokerUrl = brokerUrl,
                        lastError = "",
                        lastConnectedAt = System.currentTimeMillis(),
                        subscribedCount = subCount
                    )
                    return true
                } catch (ce: CancellationException) {
                    closeClientSilently(newClient)
                    if (client === newClient) client = null
                    throw ce
                } catch (t: Throwable) {
                    val shortUrl = brokerUrl.substringAfter("://")
                    val errMsg = (t.message ?: t.javaClass.simpleName).take(60)
                    attemptErrors.add("$shortUrl: $errMsg")
                    Log.w(TAG, "EMQX endpoint $brokerUrl connect failed ($errMsg), trying next transport...")
                    closeClientSilently(newClient)
                    if (client === newClient) {
                        closeStaleClientLocked()
                    }
                }
            }

            val summary = attemptErrors.lastOrNull() ?: "All EMQX endpoints unreachable"
            Log.e(TAG, "All EMQX transport endpoints failed to connect: ${attemptErrors.joinToString(" | ")}")
            _relayStatus.value = _relayStatus.value.copy(
                state = "DISCONNECTED",
                lastError = summary,
                subscribedCount = 0
            )
            return false
        } finally {
            isConnecting.set(false)
        }
    }

    private fun closeClientSilently(target: MqttAsyncClient?) {
        if (target == null) return
        try {
            target.setCallback(null)
            if (target.isConnected) {
                target.disconnectForcibly(100, 100)
            }
            target.close(true)
        } catch (_: Throwable) {}
    }

    private fun closeStaleClientLocked() {
        val old = client
        client = null
        synchronized(subscribedTopics) {
            subscribedTopics.clear()
        }
        closeClientSilently(old)
    }

    private fun buildConnectOptions(user: User, brokerUrl: String): MqttConnectOptions {
        val lwtPayload = org.json.JSONObject().apply {
            put("userId", user.id)
            put("senderId", user.id)
            put("name", user.displayName)
            put("senderName", user.displayName)
            put("status", "OFFLINE")
            put("type", "PHONE_OFFLINE")
            put("timestamp", System.currentTimeMillis())
            put("message", "⚠️ ${user.displayName}'s phone lost connection / went offline.")
        }.toString()

        return MqttConnectOptions().apply {
            // Disabled so Paho's internal timer never races closeStaleClientLocked() or wipes subscriptions;
            // reconnects are handled deterministically by our single coalesced reconnectJob loop.
            isAutomaticReconnect = false
            isCleanSession = true
            connectionTimeout = 6
            // 240s AlarmManager-backed keepalive: only 15 tiny 2-byte pings/hour (12x fewer wakeups than 20s)
            // while keeping the socket alive through Android Doze for instant (<1s) incoming rings!
            keepAliveInterval = 240
            maxInflight = 100
            if (brokerUrl.startsWith("ssl://") || brokerUrl.startsWith("wss://")) {
                try {
                    socketFactory = javax.net.ssl.SSLSocketFactory.getDefault()
                } catch (_: Throwable) {}
            }
            // LWT is non-retained so brief cellular handoffs never leave a permanent OFFLINE flag
            setWill("pinpulse/v1/user/${user.id}/status", lwtPayload.toByteArray(StandardCharsets.UTF_8), 1, false)
        }
    }

    private fun createMqttCallback(user: User, ownerClient: MqttAsyncClient): MqttCallbackExtended {
        return object : MqttCallbackExtended {
            override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                Log.d(TAG, "MQTT connectComplete to $serverURI (reconnect=$reconnect)")
            }

            override fun connectionLost(cause: Throwable?) {
                if (client !== ownerClient) {
                    Log.d(TAG, "Ignored connectionLost from retired MQTT client")
                    return
                }
                if (isDozeSleeping && !isAppInForeground) {
                    Log.d(TAG, "Ignoring connectionLost while in FCM Doze-Sleep")
                    return
                }
                val errMsg = cause?.message ?: "Connection lost"
                Log.w(TAG, "MQTT Connection lost: $errMsg — clearing subscriptions and scheduling reconnect")
                synchronized(subscribedTopics) {
                    subscribedTopics.clear()
                }
                _relayStatus.value = _relayStatus.value.copy(
                    state = "DISCONNECTED",
                    lastError = errMsg.take(120),
                    subscribedCount = 0
                )
                val activeUser = currentUser ?: AppPreferences(context).loadCurrentUser() ?: user
                if (currentUser != null || AppPreferences(context).loadCurrentUser() != null) {
                    startOrKickReconnectLoop(activeUser, forceResubscribe = true, forceResetClient = false, resetBackoff = false)
                }
            }

            override fun messageArrived(topic: String?, message: MqttMessage?) {
                if (topic == null || message == null) return
                lastMessageReceivedRealtime = SystemClock.elapsedRealtime()
                val currentStatus = _relayStatus.value
                _relayStatus.value = currentStatus.copy(
                    state = if (ownerClient.isConnected) "CONNECTED" else currentStatus.state,
                    lastPacketReceivedAt = System.currentTimeMillis(),
                    packetsReceived = currentStatus.packetsReceived + 1L
                )
                val payload = String(message.payload, StandardCharsets.UTF_8)
                handleIncomingMessage(topic, payload, message.isRetained)
            }

            override fun deliveryComplete(token: IMqttDeliveryToken?) {}
        }
    }

    private fun buildCoreUserTopics(user: User): List<String> {
        val emailTag = if (user.email.isNotBlank()) cleanEmail(user.email) else ""
        val codeUpper = user.friendCode.trim().uppercase()
        val rawEmailLower = user.email.trim().lowercase()

        // Highest-priority live radar & siren channels come FIRST.
        // Intentionally do NOT subscribe to global `pinpulse/v1/network/live` on client phones:
        // clients subscribe to each friend/group member's own `/user/{id}/loc` so strangers never wake the radio!
        val coreTopics = mutableListOf(
            "pinpulse/v1/ring/${user.id}",
            "pinpulse/v1/ring_pending/${user.id}",
            "pinpulse/v1/ring/broadcast",
            "pinpulse/v1/user/${user.id}/loc",
            "pinpulse/v1/user/${user.id}/status",
            "pinpulse/v1/direct/${user.id}",
            "pinpulse/v1/alerts/${user.id}",
            "pinpulse/v1/alerts/broadcast",
            "pinpulse/v1/invites/${user.id}",
            "pinpulse/v1/invites/broadcast",
            "pinpulse/v1/watch/${user.id}",
            "pinpulse/v1/watch/all",
            "pinpulse/v1/admin/broadcast/force_update",
            "pinpulse/v1/admin/broadcast/user_update",
            "pinpulse/v1/admin/broadcast/silence",
            "pinpulse/v1/admin/users/${user.id}",
            "pinpulse/v1/admin/broadcast"
        )

        if (codeUpper.isNotBlank()) {
            coreTopics.add("pinpulse/v1/code/$codeUpper")
            coreTopics.add("pinpulse/v1/code/${codeUpper.replace("-", "")}")
            coreTopics.add("pinpulse/v1/code/${codeUpper.lowercase()}")
            coreTopics.add("pinpulse/v1/invites/$codeUpper")
            coreTopics.add("pinpulse/v1/alerts/$codeUpper")
            coreTopics.add("pinpulse/v1/ring/$codeUpper")
            coreTopics.add("pinpulse/v1/ring/${codeUpper.replace("-", "")}")
            coreTopics.add("pinpulse/v1/ring/${codeUpper.lowercase()}")
            coreTopics.add("pinpulse/v1/ring_pending/$codeUpper")
            coreTopics.add("pinpulse/v1/registry/code/$codeUpper")
            coreTopics.add("pinpulse/v1/registry/code/${codeUpper.replace("-", "")}")
            coreTopics.add("pinpulse/v1/admin/users/$codeUpper")
        }

        if (emailTag.isNotBlank()) {
            coreTopics.add("pinpulse/v1/code/$emailTag")
            coreTopics.add("pinpulse/v1/invites/$emailTag")
            coreTopics.add("pinpulse/v1/alerts/$emailTag")
            coreTopics.add("pinpulse/v1/ring/$emailTag")
            coreTopics.add("pinpulse/v1/ring_pending/$emailTag")
            coreTopics.add("pinpulse/v1/registry/email/$emailTag")
            coreTopics.add("pinpulse/v1/admin/users/$emailTag")
            if (rawEmailLower.isNotBlank() && rawEmailLower != emailTag) {
                coreTopics.add("pinpulse/v1/ring/$rawEmailLower")
                coreTopics.add("pinpulse/v1/alerts/$rawEmailLower")
            }
        }
        return coreTopics
    }

    private fun subscribeTopicsLocked(activeClient: MqttAsyncClient, topics: List<String>, qos: Int = 1): Boolean {
        val clean = topics.map { it.trim() }.filter { it.isNotBlank() && !it.contains("\u0000") }.distinct()
        if (clean.isEmpty()) return true
        if (!activeClient.isConnected) {
            synchronized(subscribedTopics) { subscribedTopics.clear() }
            return false
        }

        var subscribedAny = false
        for (chunk in clean.chunked(SUBSCRIBE_CHUNK_SIZE)) {
            if (!activeClient.isConnected) {
                synchronized(subscribedTopics) { subscribedTopics.clear() }
                return false
            }
            try {
                val qosArray = IntArray(chunk.size) { qos }
                activeClient.subscribe(chunk.toTypedArray(), qosArray).waitForCompletion(PAHO_ACTION_TIMEOUT_MS)
                synchronized(subscribedTopics) {
                    subscribedTopics.addAll(chunk)
                }
                subscribedAny = true
            } catch (t: Throwable) {
                Log.w(TAG, "Chunk subscribe (${chunk.size} topics) failed (${t.message}) — falling back per-topic")
                if (!activeClient.isConnected) {
                    synchronized(subscribedTopics) { subscribedTopics.clear() }
                    return false
                }
                for (single in chunk) {
                    if (!activeClient.isConnected) {
                        synchronized(subscribedTopics) { subscribedTopics.clear() }
                        return false
                    }
                    try {
                        activeClient.subscribe(single, qos).waitForCompletion(PAHO_ACTION_TIMEOUT_MS)
                        synchronized(subscribedTopics) {
                            subscribedTopics.add(single)
                        }
                        subscribedAny = true
                    } catch (se: Throwable) {
                        Log.w(TAG, "Single topic subscribe failed for '$single': ${se.message}")
                        synchronized(subscribedTopics) {
                            subscribedTopics.remove(single)
                        }
                    }
                }
            }
        }
        val totalSubs = synchronized(subscribedTopics) { subscribedTopics.size }
        _relayStatus.value = _relayStatus.value.copy(subscribedCount = totalSubs)
        Log.d(TAG, "Subscribed chunked batch (${clean.size} requested, $totalSubs total active)")
        return subscribedAny && activeClient.isConnected
    }

    private fun resubscribeUserChannelsLocked(activeClient: MqttAsyncClient, user: User): Boolean {
        val allTopics = mutableListOf<String>()
        allTopics.addAll(buildCoreUserTopics(user))
        synchronized(desiredTopics) {
            allTopics.addAll(desiredTopics)
        }
        val ok = subscribeTopicsLocked(activeClient, allTopics.distinct(), qos = 1)
        val hasCore = synchronized(subscribedTopics) {
            user.id.isBlank() || subscribedTopics.contains("pinpulse/v1/ring/${user.id}")
        }
        if (!ok || !hasCore) {
            synchronized(subscribedTopics) {
                subscribedTopics.clear()
            }
            return false
        }
        publishUserRegistryIfNeeded(user)
        return true
    }

    private fun publishOnlineStatus(user: User) {
        val onlinePayload = org.json.JSONObject().apply {
            put("userId", user.id)
            put("senderId", user.id)
            put("name", user.displayName)
            put("senderName", user.displayName)
            put("status", "ONLINE")
            put("type", "PHONE_ONLINE")
            put("timestamp", System.currentTimeMillis())
        }.toString()
        publishRetained("pinpulse/v1/user/${user.id}/status", onlinePayload, qosLevel = 1)
    }

    private fun publishUserRegistryIfNeeded(user: User) {
        val profileHash = "${user.id}|${user.displayName}|${user.friendCode}|${user.email}|${user.subscriptionPlan}|${user.accountStatus}|${user.statusMessage.orEmpty()}|${user.avatarBase64?.hashCode() ?: 0}"
        val nowElapsed = SystemClock.elapsedRealtime()
        if (profileHash == lastRegistryHash &&
            lastRegistryPublishedAtRealtime > 0L &&
            (nowElapsed - lastRegistryPublishedAtRealtime) < REGISTRY_REPUBLISH_INTERVAL_MS
        ) {
            // Reconnect after network handoff: skip uploading 4 copies of avatar/profile blob, only publish tiny ONLINE status!
            publishOnlineStatus(user)
            return
        }
        publishUserRegistry(user)
    }

    fun publishUserRegistry(user: User) {
        currentUser = user
        registerKnownUser(user)
        lastRegistryHash = "${user.id}|${user.displayName}|${user.friendCode}|${user.email}|${user.subscriptionPlan}|${user.accountStatus}|${user.statusMessage.orEmpty()}|${user.avatarBase64?.hashCode() ?: 0}"
        lastRegistryPublishedAtRealtime = SystemClock.elapsedRealtime()
        val emailTag = if (user.email.isNotBlank()) cleanEmail(user.email) else ""
        val codeUpper = user.friendCode.trim().uppercase()
        val registryPayload = gson.toJson(user)

        if (codeUpper.isNotBlank()) {
            publishRetained("pinpulse/v1/registry/code/$codeUpper", registryPayload, qosLevel = 1)
            publishRetained("pinpulse/v1/registry/code/${codeUpper.replace("-", "")}", registryPayload, qosLevel = 1)
        }
        publishRetained("pinpulse/v1/registry/user/${user.id}", registryPayload, qosLevel = 1)
        val localFriends = AppPreferences(context).loadFriends()
        // Never overwrite retained friends list with [] during initial connect/reinstall before cloud restore runs
        if (localFriends.isNotEmpty()) {
            publishFriendsList(user, localFriends)
        }
        if (emailTag.isNotBlank()) {
            publishRetained("pinpulse/v1/registry/email/$emailTag", registryPayload, qosLevel = 1)
        }

        publishOnlineStatus(user)
    }

    fun subscribeBatch(topics: List<String>, qos: Int = 1) {
        val clean = topics.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (clean.isEmpty()) return
        synchronized(desiredTopics) {
            desiredTopics.addAll(clean)
        }
        val active = client
        if (active?.isConnected != true) {
            // Do NOT queue redundant reconnect attempts on connectMutex; once connected,
            // resubscribeUserChannelsLocked() subscribes every topic in desiredTopics!
            ensureConnected()
            return
        }
        val missing = synchronized(subscribedTopics) {
            clean.filterNot { subscribedTopics.contains(it) }
        }
        if (missing.isEmpty()) return
        scope.launch {
            connectMutex.withLock {
                val c = client
                if (c?.isConnected == true) {
                    val stillMissing = synchronized(subscribedTopics) {
                        missing.filterNot { subscribedTopics.contains(it) }
                    }
                    if (stillMissing.isNotEmpty()) {
                        subscribeTopicsLocked(c, stillMissing, qos)
                    }
                } else {
                    ensureConnected()
                }
            }
        }
    }

    fun subscribe(topic: String) {
        val clean = topic.trim()
        if (clean.isBlank()) return
        subscribeBatch(listOf(clean), qos = 1)
    }

    fun unsubscribe(topic: String) {
        val clean = topic.trim()
        if (clean.isBlank()) return
        synchronized(desiredTopics) {
            desiredTopics.remove(clean)
        }
        synchronized(subscribedTopics) {
            subscribedTopics.remove(clean)
        }
        scope.launch {
            connectMutex.withLock {
                try {
                    if (client?.isConnected == true) {
                        client?.unsubscribe(clean)?.waitForCompletion(PAHO_ACTION_TIMEOUT_MS)
                    }
                } catch (e: Throwable) {
                    Log.e(TAG, "Unsubscribe error: ${e.message}")
                }
            }
        }
    }

    private suspend fun ensureConnectedForPublish(waitForConnectMs: Long = 8_000L): MqttAsyncClient? {
        client?.takeIf { it.isConnected }?.let { return it }
        val u = currentUser ?: AppPreferences(context).loadCurrentUser() ?: return null
        ensureConnected(u, resetBackoff = false, allowWakeFromDoze = true)
        if (!isAppInForeground) {
            scheduleIdleDozeSleepCheck()
        }
        if (waitForConnectMs <= 0L) {
            return client?.takeIf { it.isConnected }
        }
        val deadline = SystemClock.elapsedRealtime() + waitForConnectMs
        while (SystemClock.elapsedRealtime() < deadline) {
            client?.takeIf { it.isConnected }?.let { return it }
            delay(250L)
        }
        return client?.takeIf { it.isConnected }
    }

    private fun publishDirectOnClient(
        activeClient: MqttAsyncClient,
        topic: String,
        payload: String,
        retained: Boolean,
        qosLevel: Int
    ): Boolean {
        return try {
            if (!activeClient.isConnected) return false
            val message = MqttMessage(payload.toByteArray(StandardCharsets.UTF_8)).apply {
                qos = qosLevel
                isRetained = retained
            }
            activeClient.publish(topic, message).waitForCompletion(PAHO_ACTION_TIMEOUT_MS)
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Publish error to $topic: ${t.message}")
            if (!activeClient.isConnected || t.message?.contains("not connected", ignoreCase = true) == true ||
                t.message?.contains("timed out", ignoreCase = true) == true
            ) {
                handleBrokenSocket(activeClient, "Publish error: ${t.message ?: t.javaClass.simpleName}")
            }
            false
        }
    }

    fun publish(topic: String, payload: String, retained: Boolean = false, qosLevel: Int = 0) {
        scope.launch {
            val activeClient = client?.takeIf { it.isConnected } ?: run {
                // Only wait for reconnect on QoS 1 / retained critical publishes;
                // QoS 0 streaming heartbeats & watch pings kick reconnect without piling up coroutines.
                val waitMs = if (qosLevel > 0 || retained) 8_000L else 0L
                ensureConnectedForPublish(waitForConnectMs = waitMs)
            } ?: return@launch
            publishDirectOnClient(activeClient, topic, payload, retained, qosLevel)
        }
    }

    fun publishRetained(topic: String, payload: String, qosLevel: Int = 0) {
        publish(topic, payload, retained = true, qosLevel = qosLevel)
    }

    @Volatile
    private var lastLocationPublishedAtRealtime: Long = 0L

    fun publishLocation(packet: LocationPacket, force: Boolean = false) {
        val statusUpper = packet.accountStatus.uppercase()
        if (!force && (statusUpper == "BANNED" || statusUpper == "DEACTIVATED" || statusUpper == "DELETED")) {
            return
        }
        val rateSec = packet.rateLimitSec.coerceIn(1, 300)
        val minIntervalMs = (rateSec * 1000L) - 150L
        val nowRealtime = android.os.SystemClock.elapsedRealtime()
        if (!force && lastLocationPublishedAtRealtime > 0L && (nowRealtime - lastLocationPublishedAtRealtime) < minIntervalMs) {
            return
        }
        lastLocationPublishedAtRealtime = nowRealtime

        val payload = gson.toJson(packet)
        // Publish retained location on user channel with QoS 0 for instant caching
        publishRetained("pinpulse/v1/user/${packet.userId}/loc", payload, qosLevel = 0)
        // Broadcast location on live network with QoS 0 for immediate zero-delay streaming
        publish("pinpulse/v1/network/live", payload, qosLevel = 0)
    }

    fun publishWatchPing(targetUserId: String) {
        if (targetUserId.isBlank()) return
        val me = currentUser ?: AppPreferences(context).loadCurrentUser()
        val payload = """{"watcherId":"${me?.id ?: ""}","timestamp":${System.currentTimeMillis()}}"""
        publish("pinpulse/v1/watch/$targetUserId", payload, qosLevel = 0)
    }

    fun publishWatchAllPing() {
        val me = currentUser ?: AppPreferences(context).loadCurrentUser()
        val payload = """{"watcherId":"${me?.id ?: "admin"}","timestamp":${System.currentTimeMillis()}}"""
        publish("pinpulse/v1/watch/all", payload, qosLevel = 0)
    }

    fun sendFriendRequest(request: FriendRequest, targetEmail: String = "") {
        val payload = gson.toJson(request)
        // 1. Send to recipient's friend code channels
        if (request.toFriendCode.isNotBlank()) {
            val code = request.toFriendCode.trim().uppercase()
            publishRetained("pinpulse/v1/invites/$code", payload, qosLevel = 1)
            publish("pinpulse/v1/code/$code", payload, qosLevel = 1)
        }
        // 2. Send to recipient's direct user ID channel
        if (request.toUserId.isNotBlank()) {
            publishRetained("pinpulse/v1/invites/${request.toUserId}", payload, qosLevel = 1)
            publish("pinpulse/v1/direct/${request.toUserId}", payload, qosLevel = 1)
        }
        // 3. If target is an email, send to cleaned email channel
        if (targetEmail.contains("@")) {
            val emailTag = cleanEmail(targetEmail)
            publishRetained("pinpulse/v1/invites/$emailTag", payload, qosLevel = 1)
            publish("pinpulse/v1/code/$emailTag", payload, qosLevel = 1)
        }
        // 4. Universal broadcast fallback so recipient device catches invite regardless of address style
        publish("pinpulse/v1/invites/broadcast", payload, qosLevel = 1)
    }

    fun registerKnownUser(user: User) {
        if (user.id.isBlank()) return
        val existing = registeredUsersMap[user.id]
        val merged = if (existing != null) {
            user.copy(
                friendCode = user.friendCode.ifBlank { existing.friendCode },
                email = user.email.ifBlank { existing.email },
                avatarBase64 = user.avatarBase64 ?: existing.avatarBase64,
                statusMessage = user.statusMessage ?: existing.statusMessage
            )
        } else {
            user
        }
        registeredUsersMap[merged.id] = merged
        if (merged.friendCode.isNotBlank()) {
            val codeUpper = merged.friendCode.trim().uppercase()
            registeredUsersMap[codeUpper] = merged
            registeredUsersMap[codeUpper.replace("-", "")] = merged
        }
        if (merged.email.isNotBlank()) {
            registeredUsersMap[merged.email.trim().lowercase()] = merged
            registeredUsersMap[cleanEmail(merged.email)] = merged
        }
        _registeredUsers.value = registeredUsersMap.toMap()
    }

    fun publishGroupInfo(group: Group) {
        val payload = gson.toJson(group)
        publishRetained("pinpulse/v1/groups/${group.code}/info", payload, qosLevel = 1)
    }

    fun broadcastAlert(targetCodeOrId: String, alert: AlertMessage) {
        val payload = gson.toJson(alert)
        publish("pinpulse/v1/alerts/$targetCodeOrId", payload, qosLevel = 1)
        publish("pinpulse/v1/code/$targetCodeOrId", payload, qosLevel = 1)
    }

    fun cleanEmail(email: String): String {
        return email.trim().lowercase().replace("@", "_at_").replace(".", "_dot_")
    }

    fun publishAccountBackup(email: String, accountJson: String) {
        if (email.isBlank()) return
        val topic = "pinpulse/v1/accounts/${cleanEmail(email)}/backup"
        publishRetained(topic, accountJson, qosLevel = 1)
    }

    private fun buildTargetRingTopics(
        targetUserId: String,
        targetFriendCode: String,
        targetEmail: String
    ): Pair<List<String>, List<String>> {
        val cleanUserId = targetUserId.trim()
        val cleanCode = targetFriendCode.trim().uppercase()
        val cleanEmailTag = if (targetEmail.contains("@")) cleanEmail(targetEmail) else ""
        val rawEmailLower = targetEmail.trim().lowercase()

        val liveTopics = mutableListOf<String>()
        val pendingTopics = mutableListOf<String>()

        if (cleanUserId.isNotBlank()) {
            liveTopics.add("pinpulse/v1/ring/$cleanUserId")
            liveTopics.add("pinpulse/v1/alerts/$cleanUserId")
            pendingTopics.add("pinpulse/v1/ring_pending/$cleanUserId")
        }
        if (cleanCode.isNotBlank() && cleanCode != "----") {
            liveTopics.add("pinpulse/v1/ring/$cleanCode")
            liveTopics.add("pinpulse/v1/ring/${cleanCode.replace("-", "")}")
            liveTopics.add("pinpulse/v1/ring/${cleanCode.lowercase()}")
            liveTopics.add("pinpulse/v1/alerts/$cleanCode")
            pendingTopics.add("pinpulse/v1/ring_pending/$cleanCode")
        }
        if (cleanEmailTag.isNotBlank()) {
            liveTopics.add("pinpulse/v1/ring/$cleanEmailTag")
            liveTopics.add("pinpulse/v1/alerts/$cleanEmailTag")
            pendingTopics.add("pinpulse/v1/ring_pending/$cleanEmailTag")
            if (rawEmailLower.isNotBlank() && rawEmailLower != cleanEmailTag) {
                liveTopics.add("pinpulse/v1/ring/$rawEmailLower")
                liveTopics.add("pinpulse/v1/alerts/$rawEmailLower")
            }
        }
        return Pair(liveTopics.distinct(), pendingTopics.distinct())
    }

    private fun clearOwnPendingRingTopics() {
        val me = currentUser ?: AppPreferences(context).loadCurrentUser() ?: return
        val topicsToClear = mutableListOf<String>()
        if (me.id.isNotBlank()) {
            topicsToClear.add("pinpulse/v1/ring_pending/${me.id.trim()}")
        }
        val codeUpper = me.friendCode.trim().uppercase()
        if (codeUpper.isNotBlank()) {
            topicsToClear.add("pinpulse/v1/ring_pending/$codeUpper")
        }
        if (me.email.contains("@")) {
            topicsToClear.add("pinpulse/v1/ring_pending/${cleanEmail(me.email)}")
        }
        topicsToClear.distinct().forEach { t ->
            publishRetained(t, "", qosLevel = 1)
        }
    }

    fun sendRingCommand(
        targetUserId: String,
        targetFriendCode: String,
        callerName: String,
        targetEmail: String = "",
        onResult: ((Boolean) -> Unit)? = null
    ) {
        val savedMe = currentUser ?: AppPreferences(context).loadCurrentUser()
        val callerId = savedMe?.id ?: ""
        val callerCode = savedMe?.friendCode ?: ""
        val callerEmail = savedMe?.email ?: ""
        val now = System.currentTimeMillis()
        val ringId = "ring_${now}_" + java.util.UUID.randomUUID().toString().replace("-", "").take(8)

        val payload = org.json.JSONObject().apply {
            put("type", "RING_PHONE")
            put("ringId", ringId)
            put("callerName", callerName)
            put("callerId", callerId)
            put("callerCode", callerCode)
            put("callerEmail", callerEmail)
            put("timestamp", now)
        }.toString()

        val (liveTopics, pendingTopics) = buildTargetRingTopics(targetUserId, targetFriendCode, targetEmail)
        if (liveTopics.isEmpty()) {
            onResult?.invoke(false)
            return
        }

        // Dispatch high-priority FCM wake signal in parallel with MQTT (same ringId for exact dedup!)
        FirestoreAccountRepository.dispatchWakeSignal(
            context = context,
            type = "RING_PHONE",
            targetUserId = targetUserId,
            targetEmail = targetEmail,
            targetFriendCode = targetFriendCode,
            ringId = ringId
        )

        scope.launch {
            val activeClient = ensureConnectedForPublish()
            if (activeClient == null) {
                Log.w(TAG, "sendRingCommand failed: MQTT broker unreachable")
                onResult?.invoke(false)
                return@launch
            }
            var publishedAny = false
            for (t in liveTopics) {
                if (publishDirectOnClient(activeClient, t, payload, retained = false, qosLevel = 1)) {
                    publishedAny = true
                }
            }
            for (pt in pendingTopics) {
                if (publishDirectOnClient(activeClient, pt, payload, retained = true, qosLevel = 1)) {
                    publishedAny = true
                }
            }
            onResult?.invoke(publishedAny)
        }
    }

    fun sendStopRingCommand(
        targetUserId: String,
        targetFriendCode: String,
        callerName: String,
        targetEmail: String = "",
        onResult: ((Boolean) -> Unit)? = null
    ) {
        val savedMe = currentUser ?: AppPreferences(context).loadCurrentUser()
        val callerId = savedMe?.id ?: ""
        val callerCode = savedMe?.friendCode ?: ""
        val callerEmail = savedMe?.email ?: ""
        val now = System.currentTimeMillis()
        val stopId = "stop_${now}_" + java.util.UUID.randomUUID().toString().replace("-", "").take(8)

        val payload = org.json.JSONObject().apply {
            put("type", "STOP_RING")
            put("ringId", stopId)
            put("callerName", callerName)
            put("callerId", callerId)
            put("callerCode", callerCode)
            put("callerEmail", callerEmail)
            put("timestamp", now)
        }.toString()

        val (liveTopics, pendingTopics) = buildTargetRingTopics(targetUserId, targetFriendCode, targetEmail)
        if (liveTopics.isEmpty() && pendingTopics.isEmpty()) {
            onResult?.invoke(false)
            return
        }

        // Dispatch high-priority FCM STOP_RING wake signal in parallel with MQTT
        FirestoreAccountRepository.dispatchWakeSignal(
            context = context,
            type = "STOP_RING",
            targetUserId = targetUserId,
            targetEmail = targetEmail,
            targetFriendCode = targetFriendCode,
            ringId = stopId
        )

        scope.launch {
            val activeClient = ensureConnectedForPublish()
            if (activeClient == null) {
                Log.w(TAG, "sendStopRingCommand failed: MQTT broker unreachable")
                onResult?.invoke(false)
                return@launch
            }
            var publishedAny = false
            // Wipe retained ring_pending first so reconnecting target never replays a stopped ring
            for (pt in pendingTopics) {
                if (publishDirectOnClient(activeClient, pt, "", retained = true, qosLevel = 1)) {
                    publishedAny = true
                }
            }
            for (t in liveTopics) {
                if (publishDirectOnClient(activeClient, t, payload, retained = false, qosLevel = 1)) {
                    publishedAny = true
                }
            }
            onResult?.invoke(publishedAny)
        }
    }

    private suspend fun handleIncomingRingOrStop(topic: String, payload: String) {
        val trimmed = payload.trim()
        // Empty payload is an MQTT retained-clear event — never treat as a ring or re-clear in a loop!
        if (trimmed.isEmpty() || trimmed == "{}") return

        val isPendingTopic = topic.contains("/ring_pending/")
        val json = try {
            org.json.JSONObject(trimmed)
        } catch (_: Exception) {
            null
        }

        val type = json?.optString("type", "")?.trim().orEmpty()
        val ringId = json?.optString("ringId", "")?.trim().orEmpty()
        val caller = json?.optString("callerName", "")?.trim()?.ifBlank { "A friend" } ?: "A friend"
        val callerId = json?.optString("callerId", "")?.trim().orEmpty()
        val callerCode = json?.optString("callerCode", "")?.trim().orEmpty()
        val callerEmail = json?.optString("callerEmail", "")?.trim().orEmpty()
        val packetTs = json?.optLong("timestamp", 0L) ?: 0L

        val isStop = type == "STOP_RING" ||
            type == "STOP_SIREN" ||
            trimmed.contains("\"STOP_RING\"") ||
            trimmed.contains("\"STOP_SIREN\"")

        // Always clear consumed retained ring_pending topic immediately
        if (isPendingTopic) {
            publishRetained(topic, "", qosLevel = 1)
        }

        // 1. Process STOP_RING / STOP_SIREN BEFORE VIP caller filter so remote silence always succeeds!
        if (isStop) {
            val now = System.currentTimeMillis()
            val shouldEmitStopAlert: Boolean
            synchronized(ringDedupLock) {
                lastStopRingTime = now
                if (ringId.isNotBlank() && !handledRingIds.add(ringId)) {
                    shouldEmitStopAlert = false
                } else if (now - lastStopAlertEmittedTime < 2500L) {
                    shouldEmitStopAlert = false
                } else {
                    lastStopAlertEmittedTime = now
                    shouldEmitStopAlert = true
                }
                pruneBoundedSet(handledRingIds)
            }
            Log.d(TAG, "Remote silence command received from $caller on $topic")
            com.pinpulse.radar.util.SirenHelper.stop(context)
            clearOwnPendingRingTopics()
            if (shouldEmitStopAlert) {
                _alerts.emit(
                    AlertMessage(
                        senderId = "system",
                        senderName = caller,
                        type = "SIREN_STOPPED_REMOTELY",
                        message = "🛑 Alarm silenced remotely by $caller."
                    )
                )
            }
            return
        }

        // 2. Enforce VIP Ring Allow-List / Block-List (even if JSON was malformed), honoring Admin Console override
        val isAdminOverride = json?.optBoolean("adminOverride", false) == true || json?.optBoolean("isAdmin", false) == true
        val appPrefs = AppPreferences(context)
        val me = currentUser ?: appPrefs.loadCurrentUser()
        if (!isAdminOverride && AppPreferences.canControlIncomingRings(me?.email)) {
            val effectiveCallerName = if (json != null) caller else ""
            if (!appPrefs.isUserAllowedToRing(callerId, callerCode, callerEmail, effectiveCallerName)) {
                Log.d(TAG, "Silently dropped ring command from blocked/unallowed caller: $caller ($callerId)")
                return
            }
        }

        // 3. Enforce strict 45s TTL on retained ring_pending catch-up packets
        val now = System.currentTimeMillis()
        if (isPendingTopic) {
            if (packetTs <= 0L || kotlin.math.abs(now - packetTs) > PENDING_RING_TTL_MS) {
                Log.d(TAG, "Ignored expired ring_pending packet on $topic (ts=$packetTs, now=$now)")
                return
            }
        }

        // 4. Synchronized ringId + timestamp deduplication (never re-triggering after local/remote Stop!)
        val shouldTriggerRing: Boolean = synchronized(ringDedupLock) {
            val withinPostStopGuard = (now - lastStopRingTime) < 2500L &&
                (packetTs <= 0L || packetTs <= lastStopRingTime)
            if (ringId.isNotBlank()) {
                if (handledRingIds.contains(ringId) || withinPostStopGuard) {
                    false
                } else {
                    handledRingIds.add(ringId)
                    pruneBoundedSet(handledRingIds)
                    lastIncomingRingTime = now
                    true
                }
            } else {
                if (withinPostStopGuard || (now - lastIncomingRingTime) < 3000L) {
                    false
                } else {
                    lastIncomingRingTime = now
                    true
                }
            }
        }

        if (shouldTriggerRing) {
            com.pinpulse.radar.util.SirenHelper.ring(context, caller)
        }
    }

    /**
     * Unified entry point for FCM high-priority RING_PHONE push messages.
     * Reuses the exact same caller allow/block guard, 45s TTL, and ringId dedup as MQTT.
     */
    fun handleExternalRingPush(
        ringId: String,
        callerId: String,
        callerName: String,
        callerCode: String,
        callerEmail: String,
        timestamp: Long,
        isAdminOverride: Boolean = false
    ) {
        val displayCaller = callerName.trim().ifBlank { "A friend" }
        val appPrefs = AppPreferences(context)
        val me = currentUser ?: appPrefs.loadCurrentUser()
        if (!isAdminOverride && AppPreferences.canControlIncomingRings(me?.email)) {
            if (!appPrefs.isUserAllowedToRing(callerId, callerCode, callerEmail, displayCaller)) {
                Log.d(TAG, "FCM RING_PHONE silently dropped from blocked/unallowed caller: $displayCaller ($callerId)")
                return
            }
        }

        val now = System.currentTimeMillis()
        if (timestamp > 0L && kotlin.math.abs(now - timestamp) > PENDING_RING_TTL_MS) {
            Log.d(TAG, "Ignored expired FCM RING_PHONE (ts=$timestamp, now=$now)")
            return
        }

        val shouldTrigger = synchronized(ringDedupLock) {
            val withinPostStopGuard = (now - lastStopRingTime) < 2500L &&
                (timestamp <= 0L || timestamp <= lastStopRingTime)
            if (ringId.isNotBlank()) {
                if (handledRingIds.contains(ringId) || withinPostStopGuard) {
                    false
                } else {
                    handledRingIds.add(ringId)
                    pruneBoundedSet(handledRingIds)
                    lastIncomingRingTime = now
                    true
                }
            } else {
                if (withinPostStopGuard || (now - lastIncomingRingTime) < 3000L) {
                    false
                } else {
                    lastIncomingRingTime = now
                    true
                }
            }
        }
        if (shouldTrigger) {
            com.pinpulse.radar.util.SirenHelper.ring(context, displayCaller)
        }
    }

    /**
     * Unified entry point for FCM high-priority STOP_RING push messages.
     */
    fun handleExternalStopPush(ringId: String, callerName: String) {
        val displayCaller = callerName.trim().ifBlank { "A friend" }
        val now = System.currentTimeMillis()
        val shouldEmitStopAlert: Boolean
        synchronized(ringDedupLock) {
            lastStopRingTime = now
            if (ringId.isNotBlank() && !handledRingIds.add(ringId)) {
                shouldEmitStopAlert = false
            } else if (now - lastStopAlertEmittedTime < 2500L) {
                shouldEmitStopAlert = false
            } else {
                lastStopAlertEmittedTime = now
                shouldEmitStopAlert = true
            }
            pruneBoundedSet(handledRingIds)
        }
        com.pinpulse.radar.util.SirenHelper.stop(context)
        if (isConnected()) {
            clearOwnPendingRingTopics()
        }
        if (shouldEmitStopAlert) {
            scope.launch {
                _alerts.emit(
                    AlertMessage(
                        senderId = "system",
                        senderName = displayCaller,
                        type = "SIREN_STOPPED_REMOTELY",
                        message = "🛑 Alarm silenced remotely by $displayCaller."
                    )
                )
            }
        }
    }

    /**
     * Unified entry point for FCM high-priority SOS_EMERGENCY push messages.
     */
    fun handleExternalSosPush(
        alertId: String,
        senderId: String,
        senderName: String,
        senderCode: String,
        senderEmail: String,
        message: String,
        timestamp: Long
    ) {
        val appPrefs = AppPreferences(context)
        val me = currentUser ?: appPrefs.loadCurrentUser()
        if (senderId.isNotBlank() && senderId == me?.id) return

        val now = System.currentTimeMillis()
        if (timestamp > 0L && (now - timestamp) > 60_000L) return

        if (alertId.isNotBlank()) {
            val isDup = synchronized(ringDedupLock) {
                val added = handledSosAlertIds.add(alertId)
                pruneBoundedSet(handledSosAlertIds)
                !added
            }
            if (isDup) return
        }

        val hasRingGuard = AppPreferences.canControlIncomingRings(me?.email)
        val ringAllowed = !hasRingGuard || appPrefs.isUserAllowedToRing(senderId, senderCode, senderEmail, senderName)
        val isFriendOrGroup = appPrefs.loadFriends().any {
            it.id == senderId || (it.friendCode.isNotBlank() && it.friendCode.equals(senderCode, ignoreCase = true))
        } || appPrefs.loadGroups().any { it.memberIds.contains(senderId) }

        if (isFriendOrGroup && ringAllowed) {
            val canRing = synchronized(ringDedupLock) {
                val postStopBlocked = (now - lastStopRingTime) < 2500L &&
                    (timestamp <= 0L || timestamp <= lastStopRingTime)
                if (postStopBlocked || (now - lastIncomingRingTime) < 3000L) {
                    false
                } else {
                    lastIncomingRingTime = now
                    true
                }
            }
            if (canRing) {
                com.pinpulse.radar.util.SirenHelper.ring(context, "🆘 SOS EMERGENCY: $senderName")
            }
        }

        scope.launch {
            _alerts.emit(
                AlertMessage(
                    id = alertId.ifBlank { java.util.UUID.randomUUID().toString() },
                    senderId = senderId,
                    senderName = senderName,
                    type = "SOS_EMERGENCY",
                    message = message,
                    timestamp = timestamp
                )
            )
        }
    }

    private fun handleIncomingMessage(topic: String, payload: String, isRetained: Boolean = false) {
        scope.launch {
            try {
                when {
                    topic.contains("/ring/") ||
                        topic.contains("/ring_pending/") ||
                        payload.contains("\"type\":\"RING_PHONE\"") ||
                        payload.contains("\"RING_PHONE\"") ||
                        payload.contains("\"STOP_RING\"") ||
                        payload.contains("\"STOP_SIREN\"") -> {
                        handleIncomingRingOrStop(topic, payload)
                    }
                    topic.contains("/loc") || topic.contains("/network/live") || (topic.contains("/direct/") && payload.contains("latitude")) -> {
                        val rawPacket = gson.fromJson(payload, LocationPacket::class.java)?.sanitize()
                        if (rawPacket != null && rawPacket.userId.isNotBlank()) {
                            val nowLocal = System.currentTimeMillis()
                            // Live (non-retained) packets are arriving in real time right now — stamp local receipt
                            // time so clock skew between sender and receiver phones can NEVER show a live friend offline!
                            val effectiveTs = if (!isRetained || topic.contains("/network/live")) {
                                nowLocal
                            } else if (rawPacket.timestamp > 0L) {
                                rawPacket.timestamp.coerceAtMost(nowLocal)
                            } else {
                                nowLocal
                            }
                            val packet = rawPacket.copy(timestamp = effectiveTs)
                            _locationUpdates.emit(packet)
                            val u = User(
                                id = packet.userId,
                                displayName = packet.displayName,
                                email = packet.email,
                                friendCode = packet.friendCode,
                                avatarBase64 = packet.avatarBase64,
                                statusMessage = packet.statusMessage,
                                latitude = packet.latitude,
                                longitude = packet.longitude,
                                speedKmh = packet.speedKmh,
                                batteryPercent = packet.batteryPercent,
                                isCharging = packet.isCharging,
                                isSharingLocation = packet.isSharingLocation,
                                isGpsEnabled = packet.isGpsEnabled,
                                lastUpdated = effectiveTs,
                                subscriptionPlan = packet.subscriptionPlan,
                                accountStatus = packet.accountStatus,
                                subscriptionExpiresAt = packet.subscriptionExpiresAt,
                                maxFriends = packet.maxFriends,
                                maxGroups = packet.maxGroups,
                                rateLimitSec = packet.rateLimitSec,
                                monthlyRateUsd = packet.monthlyRateUsd,
                                friendsCount = packet.friendsCount,
                                groupsCount = packet.groupsCount
                            ).sanitize()
                            registerKnownUser(u)
                        }
                    }
                    topic.startsWith("pinpulse/v1/watch/") -> {
                        com.pinpulse.radar.service.LocationTrackingService.onViewerWatching()
                    }
                    topic == "pinpulse/v1/admin/broadcast/force_update" -> {
                        try {
                            val json = org.json.JSONObject(payload)
                            val minVer = json.optString("minVersion", "").trim()
                            val mandatory = json.optBoolean("mandatory", false)
                            val appPrefs = AppPreferences(context)
                            appPrefs.setMinRequiredVersion(minVer)
                            val isOutdated = minVer.isNotBlank() && com.pinpulse.radar.util.UpdateManager.compareVersions(minVer, com.pinpulse.radar.BuildConfig.VERSION_NAME)
                            appPrefs.isMandatoryUpdateEnforced = mandatory && isOutdated
                            if (appPrefs.isMandatoryUpdateEnforced) {
                                com.pinpulse.radar.util.UpdateManager.setMandatoryEnforced(minVer, true)
                                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                    com.pinpulse.radar.util.UpdateManager.checkForUpdates(context)
                                }
                            } else if (!mandatory) {
                                com.pinpulse.radar.util.UpdateManager.setMandatoryEnforced("", false)
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Force update broadcast parse error: ${e.message}")
                        }
                    }
                    topic.contains("/admin/") -> {
                        applyAdminCommandIfTarget(topic, payload)
                        _rawMessages.emit(Pair(topic, payload))
                    }
                    topic.contains("/invites/") || (topic.contains("/code/") && payload.contains("\"status\":\"PENDING\"")) -> {
                        if (payload.isNotBlank() && payload != "{}" && payload.contains("\"fromUserId\"")) {
                            val req = gson.fromJson(payload, FriendRequest::class.java)?.sanitize()
                            if (req != null && req.fromUserId.isNotBlank()) {
                                registerKnownUser(
                                    User(
                                        id = req.fromUserId,
                                        displayName = req.fromUserName,
                                        email = req.fromUserEmail,
                                        avatarBase64 = req.fromUserAvatar,
                                        friendCode = req.fromFriendCode
                                    ).sanitize()
                                )
                                val me = currentUser ?: AppPreferences(context).loadCurrentUser()
                                val appPrefs = AppPreferences(context)
                                val currentFriends = appPrefs.loadFriends()
                                val isAlreadyFriend = currentFriends.any {
                                    it.id == req.fromUserId || (req.fromFriendCode.isNotBlank() && it.friendCode.equals(req.fromFriendCode, ignoreCase = true))
                                }
                                val isForMe = me != null && (
                                    req.toFriendCode.equals(me.friendCode, ignoreCase = true) ||
                                    req.toUserId == me.id ||
                                    (me.displayName.isNotBlank() && req.toFriendCode.equals(me.displayName, ignoreCase = true)) ||
                                    (me.email.isNotBlank() && req.toFriendCode.equals(me.email, ignoreCase = true)) ||
                                    (me.email.isNotBlank() && req.toUserId.equals(me.email, ignoreCase = true)) ||
                                    (me.email.isNotBlank() && req.toFriendCode.equals(cleanEmail(me.email), ignoreCase = true)) ||
                                    (me.email.isNotBlank() && req.toUserId.equals(cleanEmail(me.email), ignoreCase = true))
                                )
                                if (!isAlreadyFriend && isForMe && me != null) {
                                    // If we have reached our maxFriends limit (e.g. Demo = 1 friend), block incoming friend request and notify sender!
                                    if (currentFriends.size >= me.maxFriends || me.isSubscriptionExpired) {
                                        if (req.toFriendCode.isNotBlank()) publishRetained("pinpulse/v1/invites/${req.toFriendCode.uppercase()}", "")
                                        if (req.toUserId.isNotBlank()) publishRetained("pinpulse/v1/invites/${req.toUserId}", "")
                                        if (me.friendCode.isNotBlank()) publishRetained("pinpulse/v1/invites/${me.friendCode.uppercase()}", "")
                                        val rejectAlert = AlertMessage(
                                            senderId = "system",
                                            senderName = me.displayName,
                                            type = "FRIEND_LIMIT_REACHED",
                                            message = "🔒 Requested friend (${me.displayName}) is out of limit (${currentFriends.size}/${me.maxFriends} friends on ${me.planDisplayName}). Tell them to upgrade their plan!"
                                        )
                                        val rejectJson = gson.toJson(rejectAlert)
                                        if (req.fromUserId.isNotBlank()) publish("pinpulse/v1/alerts/${req.fromUserId}", rejectJson, qosLevel = 1)
                                        if (req.fromFriendCode.isNotBlank()) publish("pinpulse/v1/alerts/${req.fromFriendCode.uppercase()}", rejectJson, qosLevel = 1)
                                        Log.w(TAG, "Blocked incoming friend request from ${req.fromUserName}: our limit (${currentFriends.size}/${me.maxFriends}) is full")
                                    } else {
                                        _friendRequests.emit(req)
                                        appPrefs.addPendingRequest(req)
                                        Log.d(TAG, "Friend request saved to pending: from ${req.fromUserName} (${req.fromFriendCode})")
                                    }
                                }
                            }
                        }
                    }
                    topic.startsWith("pinpulse/v1/registry/code/") -> {
                        val codeFromTopic = topic.removePrefix("pinpulse/v1/registry/code/").trim().uppercase()
                        if (payload.isNotBlank() && payload != "{}") {
                            try {
                                val regUser = gson.fromJson(payload, User::class.java)?.sanitize()
                                if (regUser != null) {
                                    val finalUser = if (regUser.friendCode.isBlank()) regUser.copy(friendCode = codeFromTopic) else regUser
                                    registerKnownUser(finalUser)
                                }
                            } catch (e: Exception) {}
                        }
                    }
                    topic.startsWith("pinpulse/v1/registry/") -> {
                        if (payload.isNotBlank() && payload != "{}") {
                            try {
                                val regUser = gson.fromJson(payload, User::class.java)?.sanitize()
                                if (regUser != null && regUser.id.isNotBlank()) {
                                    registerKnownUser(regUser)
                                }
                            } catch (e: Exception) {}
                        }
                    }
                    topic.contains("/groups/") && topic.endsWith("/info") -> {
                        if (payload.isNotBlank() && payload != "{}") {
                            val group = gson.fromJson(payload, Group::class.java)?.sanitize()
                            if (group != null && group.id.isNotBlank()) {
                                _groupUpdates.emit(group)
                            }
                        }
                    }
                    topic.contains("/alerts/") -> {
                        if (payload.isBlank() || payload.trim() == "{}") return@launch
                        try {
                            val alert = gson.fromJson(payload, AlertMessage::class.java)?.sanitize()
                            if (alert != null) {
                                val me = currentUser ?: AppPreferences(context).loadCurrentUser()
                                val isSos = alert.type.contains("SOS", ignoreCase = true)
                                if (isSos && alert.id.isNotBlank()) {
                                    val isDuplicateSos = synchronized(ringDedupLock) {
                                        val added = handledSosAlertIds.add(alert.id)
                                        pruneBoundedSet(handledSosAlertIds)
                                        !added
                                    }
                                    if (isDuplicateSos) return@launch
                                }
                                // If this is an SOS_EMERGENCY from a friend or group member, trigger loud Siren + Vibration + System Notification!
                                if (isSos && alert.senderId != me?.id) {
                                    val now = System.currentTimeMillis()
                                    val ageMs = now - alert.timestamp
                                    if (alert.timestamp <= 0L || ageMs < 60_000L) {
                                        val appPrefs = AppPreferences(context)
                                        val hasRingGuard = AppPreferences.canControlIncomingRings(me?.email)
                                        val ringAllowed = !hasRingGuard || appPrefs.isUserAllowedToRing(alert.senderId, "", "", alert.senderName)
                                        val isFriendOrGroup = appPrefs.loadFriends().any { it.id == alert.senderId || (it.friendCode.isNotBlank() && it.friendCode.equals(alert.senderId, ignoreCase = true)) } ||
                                            appPrefs.loadGroups().any { it.memberIds.contains(alert.senderId) }
                                        if (isFriendOrGroup && ringAllowed) {
                                            val canRingFromSos = synchronized(ringDedupLock) {
                                                val postStopBlocked = (now - lastStopRingTime) < 2500L &&
                                                    (alert.timestamp <= 0L || alert.timestamp <= lastStopRingTime)
                                                if (postStopBlocked || (now - lastIncomingRingTime) < 3000L) {
                                                    false
                                                } else {
                                                    lastIncomingRingTime = now
                                                    true
                                                }
                                            }
                                            if (canRingFromSos) {
                                                com.pinpulse.radar.util.SirenHelper.ring(context, "🆘 SOS EMERGENCY: ${alert.senderName}")
                                            }
                                        }
                                    }
                                }
                                _alerts.emit(alert)
                            }
                        } catch (e: Exception) {
                            val map = gson.fromJson(payload, Map::class.java)
                            val senderName = map["senderName"]?.toString() ?: map["name"]?.toString() ?: "Friend"
                            val alert = AlertMessage(
                                senderId = map["userId"]?.toString() ?: map["senderId"]?.toString() ?: "",
                                senderName = senderName,
                                type = map["type"]?.toString() ?: "ALERT",
                                message = map["message"]?.toString() ?: "⚠️ Alert received."
                            )
                            _alerts.emit(alert)
                        }
                    }
                    topic.endsWith("/status") -> {
                        // Pass status packets to rawMessages for friend state updates without triggering noisy alert popups
                        _rawMessages.emit(Pair(topic, payload))
                    }
                    else -> {
                        _rawMessages.emit(Pair(topic, payload))
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to parse message on $topic: ${e.message}")
            }
        }
    }

    private fun applyAdminCommandIfTarget(topic: String, payload: String) {
        if (payload.isBlank() || payload == "{}") return
        try {
            val obj = org.json.JSONObject(payload)
            val type = obj.optString("type", "").trim()
            val action = obj.optString("action", "").trim()

            if (type == "SILENCE_ALL_SIRENS" || action == "SILENCE" || topic.endsWith("/silence")) {
                Log.d(TAG, "Fleet-wide siren silence command received from admin console")
                synchronized(ringDedupLock) {
                    lastStopRingTime = System.currentTimeMillis()
                }
                com.pinpulse.radar.util.SirenHelper.stop(context)
                clearOwnPendingRingTopics()
                return
            }

            val prefs = AppPreferences(context)
            val me = prefs.loadCurrentUser() ?: return

            val topicTarget = topic.substringAfterLast("/").trim()
            val targetId = obj.optString("targetUserId", obj.optString("userId", "")).trim()
            val targetCode = obj.optString("targetFriendCode", obj.optString("friendCode", "")).trim()
            val targetEmail = obj.optString("targetEmail", obj.optString("email", "")).trim()

            val cleanMyEmailTag = cleanEmail(me.email)
            val cleanMyEmailSafe = me.email.trim().lowercase().replace(Regex("[^a-z0-9]"), "_")

            val matchesMe = (targetId.isNotBlank() && targetId == me.id) ||
                (targetCode.isNotBlank() && targetCode.equals(me.friendCode, ignoreCase = true)) ||
                (targetEmail.isNotBlank() && (
                    targetEmail.equals(me.email, ignoreCase = true) ||
                    targetEmail.equals(cleanMyEmailTag, ignoreCase = true) ||
                    targetEmail.equals(cleanMyEmailSafe, ignoreCase = true)
                )) ||
                (topicTarget.isNotBlank() && topicTarget != "user_update" && topicTarget != "broadcast" && (
                    topicTarget == me.id ||
                    topicTarget.equals(me.friendCode, ignoreCase = true) ||
                    topicTarget.equals(me.email, ignoreCase = true) ||
                    topicTarget.equals(cleanMyEmailTag, ignoreCase = true) ||
                    topicTarget.equals(cleanMyEmailSafe, ignoreCase = true)
                ))

            if (!matchesMe) {
                val effectiveTarget = targetId.ifBlank { if (topicTarget != "user_update" && topicTarget != "broadcast") topicTarget else "" }
                if (effectiveTarget.isNotBlank()) {
                    val existing = registeredUsersMap[effectiveTarget]
                    if (existing != null) {
                        val newStatus = obj.optString("accountStatus", existing.accountStatus).uppercase().trim()
                        val newPlan = obj.optString("subscriptionPlan", existing.subscriptionPlan).uppercase().trim().ifBlank { existing.subscriptionPlan }
                        val newExpiresAt = when {
                            obj.optBoolean("isLifetime", false) -> 4102444800000L
                            obj.has("subscriptionExpiresAt") && obj.optLong("subscriptionExpiresAt", 0L) > 0L ->
                                obj.optLong("subscriptionExpiresAt")
                            obj.has("daysRemaining") ->
                                System.currentTimeMillis() + (obj.optDouble("daysRemaining", 7.0) * 86_400_000.0).toLong()
                            else -> existing.subscriptionExpiresAt
                        }
                        val updatedTarget = existing.copy(
                            subscriptionPlan = newPlan,
                            accountStatus = newStatus,
                            subscriptionExpiresAt = newExpiresAt
                        ).sanitize()
                        registerKnownUser(updatedTarget)
                    }
                }
                return
            }

            // Handle Master Admin Force-Add Friend
            if (type == "FORCE_ADD_FRIEND" || obj.has("forceAddFriend") || obj.has("addFriend")) {
                val friendObj = obj.optJSONObject("friend") ?: obj.optJSONObject("forceAddFriend") ?: obj.optJSONObject("addFriend")
                if (friendObj != null) {
                    val fid = friendObj.optString("id", "").trim()
                    val fName = friendObj.optString("displayName", "Friend").trim()
                    val fEmail = friendObj.optString("email", "").trim()
                    val fCode = friendObj.optString("friendCode", "").trim()
                    val fAvatar = friendObj.optString("avatarBase64", null)
                    val fLat = friendObj.optDouble("latitude", 0.0)
                    val fLng = friendObj.optDouble("longitude", 0.0)

                    if (fid.isNotBlank() && fid != me.id) {
                        val currentF = prefs.loadFriends().toMutableList()
                        if (currentF.none { it.id == fid || (fCode.isNotBlank() && it.friendCode.equals(fCode, ignoreCase = true)) }) {
                            val newF = User(
                                id = fid,
                                displayName = fName,
                                email = fEmail,
                                friendCode = fCode,
                                avatarBase64 = fAvatar,
                                latitude = fLat,
                                longitude = fLng
                            ).sanitize()
                            currentF.add(newF)
                            prefs.saveFriends(currentF)
                            subscribeBatch(listOf(
                                "pinpulse/v1/user/$fid/loc",
                                "pinpulse/v1/user/$fid/status",
                                "pinpulse/v1/registry/user/$fid"
                            ))
                            publishFriendsList(me, currentF)
                            FirestoreAccountRepository.saveAccountBackup(context, explicitEmptyFriends = false)
                            Log.d(TAG, "Master Admin successfully force-added friend: $fName ($fid)")
                        }
                    }
                }
                if (!obj.has("subscriptionPlan") && !obj.has("accountStatus") && !obj.has("maxFriends")) {
                    return
                }
            }

            val newStatus = obj.optString("accountStatus", me.accountStatus).uppercase().trim()
            if (newStatus == "DELETED") {
                Log.w(TAG, "Admin DELETED account ${me.id} — clearing local session")
                com.pinpulse.radar.service.LocationTrackingService.stop(context)
                prefs.clearSession()
                return
            }

            val newPlan = obj.optString("subscriptionPlan", me.subscriptionPlan).uppercase().trim().ifBlank { me.subscriptionPlan }
            val defaultFriends = when (newPlan) {
                "FAMILY" -> 10
                "BUSINESS" -> 50
                "CUSTOM" -> 100
                else -> 1
            }
            val defaultGroups = when (newPlan) {
                "FAMILY" -> 2
                "BUSINESS" -> 10
                "CUSTOM" -> 25
                else -> 0
            }

            val newMaxFriends = if (obj.has("maxFriends")) obj.optInt("maxFriends", defaultFriends) else defaultFriends
            val newMaxGroups = if (obj.has("maxGroups")) obj.optInt("maxGroups", defaultGroups) else defaultGroups
            val newRateLimitSec = when {
                obj.has("rateLimitSec") -> obj.optInt("rateLimitSec", me.rateLimitSec).coerceIn(1, 300)
                obj.has("rateLimitSeconds") -> obj.optInt("rateLimitSeconds", me.rateLimitSec).coerceIn(1, 300)
                else -> me.rateLimitSec
            }
            val newMonthlyRate = if (obj.has("monthlyRateUsd")) obj.optDouble("monthlyRateUsd", me.monthlyRateUsd) else me.monthlyRateUsd

            val newExpiresAt = when {
                obj.optBoolean("isLifetime", false) -> 4102444800000L
                obj.has("subscriptionExpiresAt") && obj.optLong("subscriptionExpiresAt", 0L) > 0L ->
                    obj.optLong("subscriptionExpiresAt")
                obj.has("daysRemaining") ->
                    System.currentTimeMillis() + (obj.optDouble("daysRemaining", 7.0) * 86_400_000.0).toLong()
                else -> me.subscriptionExpiresAt
            }

            // Enforce friend quota trimming immediately if user has more friends than newMaxFriends (e.g. Demo = 1)
            val currentFriends = prefs.loadFriends()
            val trimmedFriends = if (currentFriends.size > newMaxFriends.coerceAtLeast(0)) {
                val kept = currentFriends.take(newMaxFriends.coerceAtLeast(0))
                val removed = currentFriends.drop(newMaxFriends.coerceAtLeast(0))
                prefs.saveFriends(kept)
                removed.forEach { rf ->
                    unsubscribe("pinpulse/v1/user/${rf.id}/loc")
                    val unfriendJson = gson.toJson(mapOf("type" to "UNFRIEND", "fromUserId" to me.id))
                    publish("pinpulse/v1/direct/${rf.id}", unfriendJson, qosLevel = 1)
                    if (rf.friendCode.isNotBlank()) publish("pinpulse/v1/code/${rf.friendCode}", unfriendJson, qosLevel = 1)
                }
                kept
            } else {
                currentFriends
            }

            // Enforce group quota trimming immediately if user has more groups than newMaxGroups (e.g. Demo = 0)
            val currentGroups = prefs.loadGroups()
            val trimmedGroups = if (currentGroups.size > newMaxGroups.coerceAtLeast(0)) {
                val keptG = currentGroups.take(newMaxGroups.coerceAtLeast(0))
                val removedG = currentGroups.drop(newMaxGroups.coerceAtLeast(0))
                prefs.saveGroups(keptG)
                removedG.forEach { rg ->
                    unsubscribe("pinpulse/v1/groups/${rg.code}/info")
                    unsubscribe("pinpulse/v1/groups/${rg.code}/events")
                }
                keptG
            } else {
                currentGroups
            }

            val updatedMe = me.copy(
                subscriptionPlan = newPlan,
                accountStatus = newStatus,
                subscriptionExpiresAt = newExpiresAt,
                maxFriends = newMaxFriends,
                maxGroups = newMaxGroups,
                rateLimitSec = newRateLimitSec,
                monthlyRateUsd = newMonthlyRate,
                friendsCount = trimmedFriends.size,
                groupsCount = trimmedGroups.size
            ).sanitize()

            prefs.saveCurrentUser(updatedMe)
            currentUser = updatedMe
            publishUserRegistry(updatedMe)
            if (trimmedFriends.isEmpty() && currentFriends.isNotEmpty()) {
                publishFriendsList(updatedMe, trimmedFriends)
            }
            FirestoreAccountRepository.saveAccountBackup(
                context,
                explicitEmptyFriends = trimmedFriends.isEmpty() && currentFriends.isNotEmpty()
            )

            if (updatedMe.isAccountCutOff) {
                com.pinpulse.radar.service.LocationTrackingService.stop(context)
            } else {
                com.pinpulse.radar.service.LocationTrackingService.start(context)
            }

            publishLocation(
                LocationPacket(
                    userId = updatedMe.id,
                    displayName = updatedMe.displayName,
                    email = updatedMe.email,
                    friendCode = updatedMe.friendCode,
                    avatarBase64 = updatedMe.avatarBase64,
                    statusMessage = updatedMe.statusMessage,
                    latitude = updatedMe.latitude,
                    longitude = updatedMe.longitude,
                    speedKmh = updatedMe.speedKmh,
                    batteryPercent = updatedMe.batteryPercent,
                    isCharging = updatedMe.isCharging,
                    isSharingLocation = updatedMe.isSharingLocation,
                    isGpsEnabled = updatedMe.isGpsEnabled,
                    timestamp = System.currentTimeMillis(),
                    subscriptionPlan = updatedMe.subscriptionPlan,
                    accountStatus = updatedMe.accountStatus,
                    subscriptionExpiresAt = updatedMe.subscriptionExpiresAt,
                    maxFriends = updatedMe.maxFriends,
                    maxGroups = updatedMe.maxGroups,
                    rateLimitSec = updatedMe.rateLimitSec,
                    monthlyRateUsd = updatedMe.monthlyRateUsd,
                    friendsCount = trimmedFriends.size,
                    groupsCount = trimmedGroups.size
                ),
                force = true
            )
            Log.i(TAG, "Admin command successfully applied to local account: Plan=$newPlan, Status=$newStatus, MaxFriends=$newMaxFriends")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to apply admin command: ${e.message}")
        }
    }

    fun publishDirectLocation(targetUserId: String, targetFriendCode: String, packet: LocationPacket) {
        val payload = gson.toJson(packet)
        if (targetUserId.isNotBlank()) {
            publish("pinpulse/v1/direct/${targetUserId.trim()}", payload, qosLevel = 0)
            publish("pinpulse/v1/user/${targetUserId.trim()}/direct_loc", payload, qosLevel = 0)
        }
        if (targetFriendCode.isNotBlank()) {
            val codeUpper = targetFriendCode.trim().uppercase()
            publish("pinpulse/v1/direct/$codeUpper", payload, qosLevel = 0)
        }
    }

    fun publishFriendsList(user: User, friends: List<User>) {
        val summary = friends.map {
            mapOf(
                "id" to it.id,
                "displayName" to it.displayName,
                "friendCode" to it.friendCode,
                "email" to it.email,
                "latitude" to it.latitude,
                "longitude" to it.longitude,
                "lastUpdated" to it.lastUpdated
            )
        }
        val payload = gson.toJson(mapOf(
            "userId" to user.id,
            "displayName" to user.displayName,
            "friendCode" to user.friendCode,
            "email" to user.email,
            "friends" to summary,
            "timestamp" to System.currentTimeMillis()
        ))
        publishRetained("pinpulse/v1/registry/friends/${user.id}", payload, qosLevel = 1)
        if (user.friendCode.isNotBlank()) {
            publishRetained("pinpulse/v1/registry/friends/${user.friendCode.trim().uppercase()}", payload, qosLevel = 1)
        }
    }

}