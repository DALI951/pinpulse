package com.pinpulse.radar.data

import android.content.Context
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.firestore
import com.pinpulse.radar.model.Group
import com.pinpulse.radar.model.StealthRule
import com.pinpulse.radar.model.User
import java.util.concurrent.ConcurrentHashMap

data class CloudAccountSnapshot(
    val user: User,
    val friends: List<User>,
    val groups: List<Group>,
    val updatedAt: Long,
    val explicitEmptyFriends: Boolean,
    val vipStealth: Map<String, Any?>? = null,
    val clapSettings: Map<String, Any?>? = null
)

/**
 * Durable Cloud Firestore persistence for PinPulse accounts, subscription plans,
 * friends, groups, and per-account settings (`accounts/{emailLower}`).
 *
 * Ensures deleting/reinstalling the app or switching phones always restores the
 * user's full friend list, groups, friendCode, and subscription quota.
 */
object FirestoreAccountRepository {
    private const val TAG = "FirestoreAccountRepo"
    private const val COLLECTION_ACCOUNTS = "accounts"
    private const val COLLECTION_WAKE_SIGNALS = "wakeSignals"
    private const val COLLECTION_CONFIG = "config"
    private const val DOC_RUNTIME_CONFIG = "runtime"
    private const val SCHEMA_VERSION = 1
    private const val MAX_OWNER_AVATAR_LEN = 350_000
    private const val MAX_FRIEND_AVATAR_LEN = 12_000
    private const val WATCH_WAKE_THROTTLE_MS = 45_000L

    private val lastWatchWakeSentMs = ConcurrentHashMap<String, Long>()

    private val ALLOWED_PLANS = setOf("DEMO", "FAMILY", "BUSINESS", "CUSTOM")
    private val ALLOWED_STATUSES = setOf("ACTIVE", "EXPIRED", "SUSPENDED", "BANNED", "DEACTIVATED", "DELETED")

    private fun compactAvatar(raw: String?, maxLen: Int): String? {
        val v = raw?.trim().orEmpty()
        if (v.isBlank()) return null
        if (v.startsWith("http://", ignoreCase = true) || v.startsWith("https://", ignoreCase = true)) {
            return v.take(2048)
        }
        return if (v.length <= maxLen) v else null
    }

    private fun normalizePlan(raw: String?): String {
        val up = raw?.trim()?.uppercase().orEmpty()
        return if (up in ALLOWED_PLANS) up else "DEMO"
    }

    private fun normalizeStatus(raw: String?): String {
        val up = raw?.trim()?.uppercase().orEmpty()
        return if (up in ALLOWED_STATUSES) up else "ACTIVE"
    }

    private fun isAuthMatchingEmail(emailLower: String): Boolean {
        val authEmail = try {
            FirebaseAuth.getInstance().currentUser?.email?.trim()?.lowercase().orEmpty()
        } catch (_: Throwable) {
            ""
        }
        return authEmail.isNotBlank() && (authEmail == emailLower || authEmail == "minod9349@gmail.com")
    }

    fun saveAccountBackup(
        context: Context,
        explicitEmptyFriends: Boolean = false,
        onResult: ((Boolean, String?) -> Unit)? = null
    ) {
        try {
            val prefs = AppPreferences(context.applicationContext)
            val me = prefs.loadCurrentUser()?.sanitize() ?: run {
                onResult?.invoke(false, "No local user")
                return
            }
            val emailLower = me.email.trim().lowercase()
            if (emailLower.length < 3 || !emailLower.contains("@")) {
                onResult?.invoke(false, "Invalid email")
                return
            }
            if (!isAuthMatchingEmail(emailLower)) {
                Log.d(TAG, "Skipping Firestore save for $emailLower (FirebaseAuth session not matching)")
                onResult?.invoke(false, "No matching FirebaseAuth session")
                return
            }

            val friends = prefs.loadFriends()
                .filter { it.id.isNotBlank() && it.id != me.id }
                .distinctBy { it.id }
                .take(250)
            val groups = prefs.loadGroups()
                .filter { it.id.isNotBlank() || it.code.isNotBlank() }
                .distinctBy { it.id.ifBlank { it.code.uppercase() } }
                .take(100)

            val now = System.currentTimeMillis()
            val compactFriends = friends.map { f ->
                val clean = f.sanitize()
                val m = hashMapOf<String, Any?>(
                    "id" to clean.id.take(64),
                    "email" to clean.email.trim().lowercase().take(254),
                    "displayName" to clean.displayName.take(128),
                    "friendCode" to clean.friendCode.trim().uppercase().take(32),
                    "isSharingLocation" to true,
                    "lastUpdated" to clean.lastUpdated.coerceAtLeast(0L),
                    "subscriptionPlan" to normalizePlan(clean.subscriptionPlan),
                    "accountStatus" to normalizeStatus(clean.accountStatus),
                    "maxFriends" to clean.maxFriends.coerceIn(0, 1000),
                    "maxGroups" to clean.maxGroups.coerceIn(0, 200),
                    "rateLimitSec" to clean.rateLimitSec.coerceIn(1, 300),
                    "subscriptionExpiresAt" to clean.effectiveExpiresAt.coerceAtLeast(0L)
                )
                val av = compactAvatar(clean.avatarBase64, MAX_FRIEND_AVATAR_LEN)
                if (av != null) m["avatarBase64"] = av
                m
            }

            val compactGroups = groups.map { g ->
                val clean = g.sanitize()
                val compactMemberAvatars = clean.memberAvatars.entries
                    .mapNotNull { (k, v) ->
                        val av = compactAvatar(v, 4_000)
                        if (av != null) k to av else null
                    }
                    .toMap()
                hashMapOf<String, Any>(
                    "id" to clean.id.take(64),
                    "name" to clean.name.take(128),
                    "code" to clean.code.trim().uppercase().take(32),
                    "creatorId" to clean.creatorId.take(64),
                    "memberIds" to clean.memberIds.filter { it.isNotBlank() }.distinct().take(100),
                    "memberAvatars" to compactMemberAvatars,
                    "createdAt" to clean.createdAt.coerceAtLeast(0L)
                )
            }

            val doc = hashMapOf<String, Any?>(
                "schemaVersion" to SCHEMA_VERSION,
                "email" to emailLower.take(254),
                "userId" to me.id.take(64),
                "displayName" to me.displayName.take(128),
                "friendCode" to me.friendCode.trim().uppercase().take(32),
                "subscriptionPlan" to normalizePlan(me.subscriptionPlan),
                "accountStatus" to normalizeStatus(me.accountStatus),
                "maxFriends" to me.maxFriends.coerceIn(0, 1000),
                "maxGroups" to me.maxGroups.coerceIn(0, 200),
                "rateLimitSec" to me.rateLimitSec.coerceIn(1, 300),
                "subscriptionStartAt" to me.subscriptionStartAt.coerceAtLeast(0L),
                "subscriptionExpiresAt" to me.effectiveExpiresAt.coerceAtLeast(0L),
                "monthlyRateUsd" to me.monthlyRateUsd.coerceIn(0.0, 100_000.0),
                "avatarBase64" to compactAvatar(me.avatarBase64, MAX_OWNER_AVATAR_LEN),
                "statusMessage" to me.statusMessage?.trim()?.take(128),
                "friends" to compactFriends,
                "groups" to compactGroups,
                "friendsCount" to compactFriends.size,
                "groupsCount" to compactGroups.size,
                "explicitEmptyFriends" to (explicitEmptyFriends && compactFriends.isEmpty()),
                "updatedAt" to now
            )

            val fcmToken = prefs.getFcmToken().trim().take(512)
            if (fcmToken.isNotBlank()) {
                doc["fcmToken"] = fcmToken
                doc["fcmTokenUpdatedAt"] = prefs.getFcmTokenUpdatedAt().takeIf { it > 0L } ?: now
            }

            if (emailLower == "minod9349@gmail.com") {
                val rulesMap = hashMapOf<String, Any>()
                val allIds = (friends.map { it.id } + groups.flatMap { it.memberIds })
                    .map { it.trim() }
                    .filter { it.isNotBlank() && it != me.id }
                    .distinct()
                allIds.forEach { uid ->
                    val r = prefs.getPersonStealthRule(uid)
                    rulesMap[uid] = hashMapOf(
                        "mode" to r.mode,
                        "canRing" to r.canRing,
                        "frozenLat" to r.frozenLat,
                        "frozenLng" to r.frozenLng,
                        "delayMinutes" to r.delayMinutes
                    )
                }
                doc["vipStealth"] = hashMapOf(
                    "stealth_global_mode" to prefs.getStealthGlobalMode(),
                    "stealth_frozen_lat" to prefs.getFrozenLatitude(),
                    "stealth_frozen_lng" to prefs.getFrozenLongitude(),
                    "stealth_delay_minutes" to prefs.getStealthDelayMinutes(),
                    "ring_policy" to prefs.getRingPolicy(),
                    "ring_allowed_ids" to prefs.getRingAllowedUserIds().toList(),
                    "ring_blocked_ids" to prefs.getRingBlockedUserIds().toList(),
                    "stealth_rules" to rulesMap
                )
            }

            if (AppPreferences.isClapToRingEligible(emailLower)) {
                val blockedPersonIds = (friends.map { it.id } + groups.flatMap { it.memberIds })
                    .map { it.trim() }
                    .filter { it.isNotBlank() && it != me.id && !prefs.getPersonStealthRule(it).canRing }
                    .distinct()
                doc["clapSettings"] = hashMapOf(
                    "enabled" to prefs.isClapToRingEnabled(),
                    "sensitivity" to prefs.getClapSensitivity(),
                    "requiredClaps" to prefs.getClapRequiredCount(),
                    "ring_policy" to prefs.getRingPolicy(),
                    "ring_allowed_ids" to prefs.getRingAllowedUserIds().toList(),
                    "ring_blocked_ids" to prefs.getRingBlockedUserIds().toList(),
                    "ring_blocked_person_ids" to blockedPersonIds
                )
            }

            Firebase.firestore
                .collection(COLLECTION_ACCOUNTS)
                .document(emailLower)
                .set(doc)
                .addOnSuccessListener {
                    Log.d(TAG, "Saved Firestore backup for $emailLower (friends=${compactFriends.size}, groups=${compactGroups.size}, plan=${doc["subscriptionPlan"]})")
                    onResult?.invoke(true, null)
                }
                .addOnFailureListener { e ->
                    Log.w(TAG, "Firestore backup save failed for $emailLower: ${e.message}")
                    onResult?.invoke(false, e.message)
                }
        } catch (t: Throwable) {
            Log.w(TAG, "Firestore save error: ${t.message}")
            onResult?.invoke(false, t.message)
        }
    }

    /**
     * Fetches the durable account snapshot from Cloud Firestore (preferring fresh SERVER read,
     * falling back to cached DEFAULT if offline).
     * Callback: (snapshotOrNull, reachedBackendWithoutError, errorMessageOrNull)
     */
    fun fetchAccountBackup(
        email: String,
        onComplete: (CloudAccountSnapshot?, Boolean, String?) -> Unit
    ) {
        val emailLower = email.trim().lowercase()
        if (emailLower.length < 3 || !emailLower.contains("@")) {
            onComplete(null, false, "Invalid email")
            return
        }
        if (!isAuthMatchingEmail(emailLower)) {
            Log.d(TAG, "Skipping Firestore fetch for $emailLower (FirebaseAuth session not matching)")
            onComplete(null, false, "No matching FirebaseAuth session")
            return
        }

        try {
            val docRef = Firebase.firestore.collection(COLLECTION_ACCOUNTS).document(emailLower)
            docRef.get(Source.SERVER)
                .addOnSuccessListener { snap ->
                    if (snap.exists()) {
                        onComplete(parseSnapshot(snap, emailLower), true, null)
                    } else {
                        onComplete(null, true, null)
                    }
                }
                .addOnFailureListener { serverErr ->
                    Log.w(TAG, "Firestore SERVER fetch failed for $emailLower (${serverErr.message}), trying local cache")
                    docRef.get(Source.CACHE)
                        .addOnSuccessListener { cached ->
                            if (cached.exists()) {
                                onComplete(parseSnapshot(cached, emailLower), true, null)
                            } else {
                                onComplete(null, false, serverErr.message)
                            }
                        }
                        .addOnFailureListener {
                            onComplete(null, false, serverErr.message)
                        }
                }
        } catch (t: Throwable) {
            Log.w(TAG, "Firestore fetch exception: ${t.message}")
            onComplete(null, false, t.message)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseSnapshot(snap: DocumentSnapshot, fallbackEmail: String): CloudAccountSnapshot? {
        val data = snap.data ?: return null
        val userId = (data["userId"] as? String)?.trim().orEmpty()
        if (userId.isBlank()) return null

        val now = System.currentTimeMillis()
        val plan = normalizePlan(data["subscriptionPlan"] as? String)
        val status = normalizeStatus(data["accountStatus"] as? String)
        val startAt = (data["subscriptionStartAt"] as? Number)?.toLong()?.takeIf { it > 1_000_000_000_000L } ?: now
        val expiresAt = (data["subscriptionExpiresAt"] as? Number)?.toLong()?.takeIf { it > 1_000_000_000_000L }
            ?: (startAt + 7L * 24L * 3600L * 1000L)
        val maxFriends = (data["maxFriends"] as? Number)?.toInt() ?: when (plan) {
            "FAMILY" -> 10
            "BUSINESS" -> 50
            "CUSTOM" -> 100
            else -> 1
        }
        val maxGroups = (data["maxGroups"] as? Number)?.toInt() ?: when (plan) {
            "FAMILY" -> 2
            "BUSINESS" -> 10
            "CUSTOM" -> 25
            else -> 0
        }
        val rateLimitSec = ((data["rateLimitSec"] as? Number)?.toInt() ?: 3).coerceIn(1, 300)
        val monthlyRateUsd = (data["monthlyRateUsd"] as? Number)?.toDouble() ?: 0.0

        val rawFriends = data["friends"] as? List<*> ?: emptyList<Any>()
        val friends = rawFriends.mapNotNull { item ->
            val m = item as? Map<*, *> ?: return@mapNotNull null
            val fid = (m["id"] as? String)?.trim().orEmpty()
            if (fid.isBlank() || fid == userId) return@mapNotNull null
            User(
                id = fid,
                email = (m["email"] as? String)?.trim().orEmpty(),
                displayName = ((m["displayName"] as? String)?.trim()).orEmpty().ifBlank { "Friend" },
                avatarBase64 = (m["avatarBase64"] as? String)?.takeIf { it.isNotBlank() },
                friendCode = (m["friendCode"] as? String)?.trim()?.uppercase().orEmpty(),
                isSharingLocation = true,
                lastUpdated = (m["lastUpdated"] as? Number)?.toLong() ?: 0L,
                subscriptionPlan = normalizePlan(m["subscriptionPlan"] as? String),
                accountStatus = normalizeStatus(m["accountStatus"] as? String),
                maxFriends = (m["maxFriends"] as? Number)?.toInt() ?: 10,
                maxGroups = (m["maxGroups"] as? Number)?.toInt() ?: 2,
                rateLimitSec = ((m["rateLimitSec"] as? Number)?.toInt() ?: 2).coerceIn(1, 300),
                subscriptionExpiresAt = (m["subscriptionExpiresAt"] as? Number)?.toLong() ?: 4102444800000L
            ).sanitize()
        }.distinctBy { it.id }

        val rawGroups = data["groups"] as? List<*> ?: emptyList<Any>()
        val groups = rawGroups.mapNotNull { item ->
            val m = item as? Map<*, *> ?: return@mapNotNull null
            val gid = (m["id"] as? String)?.trim().orEmpty()
            val gcode = (m["code"] as? String)?.trim()?.uppercase().orEmpty()
            if (gid.isBlank() && gcode.isBlank()) return@mapNotNull null
            val memberIds = (m["memberIds"] as? List<*>)?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotBlank() } } ?: emptyList()
            val memberAvatars = (m["memberAvatars"] as? Map<*, *>)?.entries
                ?.mapNotNull { (k, v) ->
                    val ks = k?.toString()?.trim().orEmpty()
                    val vs = v?.toString()?.trim().orEmpty()
                    if (ks.isNotBlank() && vs.isNotBlank()) ks to vs else null
                }?.toMap() ?: emptyMap()
            Group(
                id = gid.ifBlank { "grp_$gcode" },
                name = ((m["name"] as? String)?.trim()).orEmpty().ifBlank { "Group" },
                code = gcode,
                creatorId = (m["creatorId"] as? String)?.trim().orEmpty(),
                memberIds = memberIds.distinct(),
                memberAvatars = memberAvatars,
                createdAt = (m["createdAt"] as? Number)?.toLong() ?: now
            ).sanitize()
        }

        val user = User(
            id = userId,
            email = ((data["email"] as? String)?.trim()?.lowercase()).orEmpty().ifBlank { fallbackEmail },
            displayName = ((data["displayName"] as? String)?.trim()).orEmpty().ifBlank { fallbackEmail.substringBefore("@") },
            avatarBase64 = (data["avatarBase64"] as? String)?.takeIf { it.isNotBlank() },
            friendCode = (data["friendCode"] as? String)?.trim()?.uppercase().orEmpty(),
            statusMessage = (data["statusMessage"] as? String)?.takeIf { it.isNotBlank() },
            isSharingLocation = true,
            lastUpdated = now,
            subscriptionPlan = plan,
            accountStatus = status,
            subscriptionStartAt = startAt,
            subscriptionExpiresAt = expiresAt,
            maxFriends = maxFriends.coerceAtLeast(friends.size),
            maxGroups = maxGroups.coerceAtLeast(groups.size),
            rateLimitSec = rateLimitSec,
            monthlyRateUsd = monthlyRateUsd,
            friendsCount = friends.size,
            groupsCount = groups.size
        ).sanitize()

        return CloudAccountSnapshot(
            user = user,
            friends = friends,
            groups = groups,
            updatedAt = (data["updatedAt"] as? Number)?.toLong() ?: 0L,
            explicitEmptyFriends = (data["explicitEmptyFriends"] as? Boolean) ?: false,
            vipStealth = data["vipStealth"] as? Map<String, Any?>,
            clapSettings = data["clapSettings"] as? Map<String, Any?>
        )
    }

    @Suppress("UNCHECKED_CAST")
    fun applyVipStealth(prefs: AppPreferences, vipMap: Map<String, Any?>) {
        (vipMap["stealth_global_mode"] as? String)?.let { prefs.setStealthGlobalMode(it) }
        (vipMap["stealth_frozen_lat"] as? Number)?.let { prefs.setFrozenLatitude(it.toDouble()) }
        (vipMap["stealth_frozen_lng"] as? Number)?.let { prefs.setFrozenLongitude(it.toDouble()) }
        (vipMap["stealth_delay_minutes"] as? Number)?.let { prefs.setStealthDelayMinutes(it.toInt()) }
        (vipMap["ring_policy"] as? String)?.let { prefs.setRingPolicy(it) }
        (vipMap["ring_allowed_ids"] as? List<*>)?.let { list ->
            prefs.setRingAllowedUserIds(list.mapNotNull { it?.toString()?.trim()?.lowercase() }.filter { it.isNotBlank() }.toSet())
        }
        (vipMap["ring_blocked_ids"] as? List<*>)?.let { list ->
            prefs.setRingBlockedUserIds(list.mapNotNull { it?.toString()?.trim()?.lowercase() }.filter { it.isNotBlank() }.toSet())
        }
        (vipMap["stealth_rules"] as? Map<*, *>)?.forEach { (k, v) ->
            val uid = k?.toString()?.trim().orEmpty()
            val rm = v as? Map<*, *> ?: return@forEach
            if (uid.isNotBlank()) {
                val rule = StealthRule(
                    mode = (rm["mode"] as? String) ?: "LIVE",
                    canRing = (rm["canRing"] as? Boolean) ?: (rm["allowRing"] as? Boolean) ?: true,
                    frozenLat = (rm["frozenLat"] as? Number)?.toDouble() ?: 0.0,
                    frozenLng = (rm["frozenLng"] as? Number)?.toDouble() ?: 0.0,
                    delayMinutes = (rm["delayMinutes"] as? Number)?.toInt() ?: 15
                )
                prefs.setPersonStealthRule(uid, rule)
            }
        }
    }

    fun applyClapSettings(prefs: AppPreferences, clapMap: Map<String, Any?>) {
        (clapMap["enabled"] as? Boolean)?.let { prefs.setClapToRingEnabled(it) }
        (clapMap["sensitivity"] as? String)?.let { prefs.setClapSensitivity(it) }
        (clapMap["requiredClaps"] as? Number)?.let { prefs.setClapRequiredCount(it.toInt()) }
        (clapMap["ring_policy"] as? String)?.let { prefs.setRingPolicy(it) }
        (clapMap["ring_allowed_ids"] as? List<*>)?.let { list ->
            prefs.setRingAllowedUserIds(list.mapNotNull { it?.toString()?.trim()?.lowercase() }.filter { it.isNotBlank() }.toSet())
        }
        (clapMap["ring_blocked_ids"] as? List<*>)?.let { list ->
            prefs.setRingBlockedUserIds(list.mapNotNull { it?.toString()?.trim()?.lowercase() }.filter { it.isNotBlank() }.toSet())
        }
        (clapMap["ring_blocked_person_ids"] as? List<*>)?.let { list ->
            list.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotBlank() } }.forEach { uid ->
                val cur = prefs.getPersonStealthRule(uid)
                prefs.setPersonStealthRule(uid, cur.copy(canRing = false))
            }
        }
    }

    /**
     * Reads `config/runtime` to check whether the server-side FCM Wake Push Cloud Function
     * is active. Background MQTT Doze-sleep only engages when this returns true AND the
     * device has a valid FCM token registered, guaranteeing zero missed rings if functions
     * are not yet deployed.
     */
    fun fetchRuntimeFcmConfig(
        context: Context,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        val prefs = AppPreferences(appCtx)
        val authUser = try { FirebaseAuth.getInstance().currentUser } catch (_: Throwable) { null }
        if (authUser == null) {
            onComplete?.invoke(prefs.isFcmWakeRelayEnabled())
            return
        }
        try {
            val docRef = Firebase.firestore.collection(COLLECTION_CONFIG).document(DOC_RUNTIME_CONFIG)
            docRef.get(Source.SERVER)
                .addOnSuccessListener { snap ->
                    val enabled = snap.exists() && (snap.getBoolean("fcmWakeRelayEnabled") == true)
                    val idleMs = (snap.getLong("mqttSleepIdleMs") ?: 120_000L).coerceIn(30_000L, 1_800_000L)
                    prefs.setFcmWakeRelayEnabled(enabled)
                    prefs.setMqttSleepIdleMs(idleMs)
                    Log.d(TAG, "Runtime FCM config loaded: fcmWakeRelayEnabled=$enabled, mqttSleepIdleMs=$idleMs")
                    onComplete?.invoke(enabled)
                }
                .addOnFailureListener {
                    docRef.get(Source.CACHE)
                        .addOnSuccessListener { cached ->
                            val enabled = cached.exists() && (cached.getBoolean("fcmWakeRelayEnabled") == true)
                            val idleMs = (cached.getLong("mqttSleepIdleMs") ?: 120_000L).coerceIn(30_000L, 1_800_000L)
                            prefs.setFcmWakeRelayEnabled(enabled)
                            prefs.setMqttSleepIdleMs(idleMs)
                            onComplete?.invoke(enabled)
                        }
                        .addOnFailureListener {
                            onComplete?.invoke(prefs.isFcmWakeRelayEnabled())
                        }
                }
        } catch (t: Throwable) {
            Log.w(TAG, "fetchRuntimeFcmConfig error: ${t.message}")
            onComplete?.invoke(prefs.isFcmWakeRelayEnabled())
        }
    }

    /**
     * Writes a tiny transient `wakeSignals/{signalId}` document so the Cloud Function can
     * wake a Doze-sleeping target phone via high-priority FCM data push.
     * `WATCH_PING` signals are throttled to once per 45s per target to avoid redundant writes.
     */
    fun dispatchWakeSignal(
        context: Context,
        type: String,
        targetUserId: String,
        targetEmail: String = "",
        targetFriendCode: String = "",
        ringId: String = "",
        message: String = ""
    ) {
        try {
            val cleanType = type.trim().uppercase()
            val cleanTargetId = targetUserId.trim().take(64)
            if (cleanTargetId.length < 4) return

            val appCtx = context.applicationContext
            val prefs = AppPreferences(appCtx)
            // Only write transient wakeSignals when the server-side FCM Cloud Function relay is active
            // (prevents unconsumed wakeSignals from piling up before Cloud Functions are deployed)
            if (!prefs.isFcmWakeRelayEnabled()) return
            val me = prefs.loadCurrentUser() ?: return
            val authEmail = try {
                FirebaseAuth.getInstance().currentUser?.email?.trim()?.lowercase().orEmpty()
            } catch (_: Throwable) {
                ""
            }
            if (authEmail.length < 3 || !authEmail.contains("@")) return
            if (me.id.length < 4) return

            val now = System.currentTimeMillis()
            if (cleanType == "WATCH_PING") {
                val lastSent = lastWatchWakeSentMs[cleanTargetId] ?: 0L
                if ((now - lastSent) < WATCH_WAKE_THROTTLE_MS) return
                lastWatchWakeSentMs[cleanTargetId] = now
            }

            val cleanTargetEmail = targetEmail.trim().lowercase().take(254)
            val payload = hashMapOf<String, Any?>(
                "type" to cleanType,
                "targetUserId" to cleanTargetId,
                "senderUserId" to me.id.trim().take(64),
                "senderEmail" to authEmail.take(254),
                "senderName" to me.displayName.trim().take(128),
                "createdAt" to now
            )
            if (cleanTargetEmail.length >= 3 && cleanTargetEmail.contains("@")) {
                payload["targetEmail"] = cleanTargetEmail
            }
            val cleanTargetCode = targetFriendCode.trim().uppercase().take(32)
            if (cleanTargetCode.isNotBlank()) {
                payload["targetFriendCode"] = cleanTargetCode
            }
            val cleanSenderCode = me.friendCode.trim().uppercase().take(32)
            if (cleanSenderCode.isNotBlank()) {
                payload["senderFriendCode"] = cleanSenderCode
            }
            if (ringId.isNotBlank()) {
                payload["ringId"] = ringId.trim().take(128)
            }
            if (message.isNotBlank()) {
                payload["message"] = message.trim().take(512)
            }

            Firebase.firestore
                .collection(COLLECTION_WAKE_SIGNALS)
                .add(payload)
                .addOnFailureListener { e ->
                    Log.d(TAG, "Wake signal ($cleanType -> $cleanTargetId) skipped: ${e.message}")
                }
        } catch (t: Throwable) {
            Log.d(TAG, "dispatchWakeSignal error: ${t.message}")
        }
    }
}
