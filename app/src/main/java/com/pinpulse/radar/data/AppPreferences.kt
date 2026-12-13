package com.pinpulse.radar.data

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.pinpulse.radar.model.FriendRequest
import com.pinpulse.radar.model.Group
import com.pinpulse.radar.model.User
import com.pinpulse.radar.model.StealthRule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

class AppPreferences(context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences("pinpulse_prefs", Context.MODE_PRIVATE)
    private val gson = Gson()

    @Volatile
    private var listenerRegistered = false

    private val _currentUserFlow = lazy {
        ensureListenerRegistered()
        MutableStateFlow<User?>(loadCurrentUser())
    }
    val currentUserFlow: StateFlow<User?>
        get() = _currentUserFlow.value.asStateFlow()

    private val _friendsFlow = lazy {
        ensureListenerRegistered()
        MutableStateFlow<List<User>>(loadFriends())
    }
    val friendsFlow: StateFlow<List<User>>
        get() = _friendsFlow.value.asStateFlow()

    private val _groupsFlow = lazy {
        ensureListenerRegistered()
        MutableStateFlow<List<Group>>(loadGroups())
    }
    val groupsFlow: StateFlow<List<Group>>
        get() = _groupsFlow.value.asStateFlow()

    private val _pendingRequestsFlow = lazy {
        ensureListenerRegistered()
        MutableStateFlow<List<FriendRequest>>(loadPendingRequests())
    }
    val pendingRequestsFlow: StateFlow<List<FriendRequest>>
        get() = _pendingRequestsFlow.value.asStateFlow()

    private val _hiddenFromGeneralMapFlow = lazy {
        ensureListenerRegistered()
        MutableStateFlow<Set<String>>(loadHiddenUserIds())
    }
    val hiddenFromGeneralMapFlow: StateFlow<Set<String>>
        get() = _hiddenFromGeneralMapFlow.value.asStateFlow()

    private val _mapStyleFlow = lazy {
        ensureListenerRegistered()
        MutableStateFlow(prefs.getString("map_style", "streets") ?: "streets")
    }
    val mapStyleFlow: StateFlow<String>
        get() = _mapStyleFlow.value.asStateFlow()

    private val _selfMarkerModeFlow = lazy {
        ensureListenerRegistered()
        MutableStateFlow(prefs.getString("self_marker_mode", "FULL") ?: "FULL")
    }
    val selfMarkerModeFlow: StateFlow<String>
        get() = _selfMarkerModeFlow.value.asStateFlow()

    private val _nearbyMarkerModeFlow = lazy {
        ensureListenerRegistered()
        MutableStateFlow(prefs.getString("nearby_marker_mode", "SPREAD") ?: "SPREAD")
    }
    val nearbyMarkerModeFlow: StateFlow<String>
        get() = _nearbyMarkerModeFlow.value.asStateFlow()

    private val _hasSecurityPinFlow = lazy {
        ensureListenerRegistered()
        MutableStateFlow(hasSecurityPin())
    }
    val hasSecurityPinFlow: StateFlow<Boolean>
        get() = _hasSecurityPinFlow.value.asStateFlow()

    private val prefChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            "current_user" -> if (_currentUserFlow.isInitialized()) _currentUserFlow.value.value = loadCurrentUser()
            "friends_list" -> if (_friendsFlow.isInitialized()) _friendsFlow.value.value = loadFriends()
            "groups_list" -> if (_groupsFlow.isInitialized()) _groupsFlow.value.value = loadGroups()
            "pending_requests" -> if (_pendingRequestsFlow.isInitialized()) _pendingRequestsFlow.value.value = loadPendingRequests()
            "hidden_from_general" -> if (_hiddenFromGeneralMapFlow.isInitialized()) _hiddenFromGeneralMapFlow.value.value = loadHiddenUserIds()
            "map_style" -> if (_mapStyleFlow.isInitialized()) _mapStyleFlow.value.value = prefs.getString("map_style", "streets") ?: "streets"
            "self_marker_mode" -> if (_selfMarkerModeFlow.isInitialized()) _selfMarkerModeFlow.value.value = prefs.getString("self_marker_mode", "FULL") ?: "FULL"
            "nearby_marker_mode" -> if (_nearbyMarkerModeFlow.isInitialized()) _nearbyMarkerModeFlow.value.value = prefs.getString("nearby_marker_mode", "SPREAD") ?: "SPREAD"
            "security_pin" -> if (_hasSecurityPinFlow.isInitialized()) _hasSecurityPinFlow.value.value = hasSecurityPin()
        }
    }

    private fun ensureListenerRegistered() {
        if (!listenerRegistered) {
            synchronized(this) {
                if (!listenerRegistered) {
                    prefs.registerOnSharedPreferenceChangeListener(prefChangeListener)
                    listenerRegistered = true
                }
            }
        }
    }

    fun loadCurrentUser(): User? {
        val json = prefs.getString("current_user", null) ?: return null
        return try {
            gson.fromJson(json, User::class.java)?.sanitize()
        } catch (e: Exception) {
            null
        }
    }

    fun saveCurrentUser(user: User) {
        prefs.edit().putString("current_user", gson.toJson(user)).apply()
        if (_currentUserFlow.isInitialized()) _currentUserFlow.value.value = user
    }

    fun clearSession() {
        prefs.edit().remove("current_user").apply()
        if (_currentUserFlow.isInitialized()) _currentUserFlow.value.value = null
    }

    fun generateDeterministicUserId(email: String): String {
        val uuid = UUID.nameUUIDFromBytes(email.trim().lowercase().toByteArray()).toString().replace("-", "")
        return "usr_" + uuid.take(12)
    }

    fun generateDeterministicFriendCode(email: String, name: String): String {
        val cleanName = (if (name.isNotBlank()) name else email.substringBefore("@"))
            .filter { it.isLetter() }
            .take(4)
            .uppercase()
            .ifEmpty { "PIN" }
        val hash = Math.abs(email.trim().lowercase().hashCode())
        val num = (hash % 9000) + 1000
        return "$cleanName-$num"
    }

    fun generateFriendCode(name: String): String {
        val cleanName = name.filter { it.isLetter() }.take(4).uppercase().ifEmpty { "PIN" }
        val randomNum = (1000..9999).random()
        return "$cleanName-$randomNum"
    }

    // --- Friends ---

    fun loadFriends(): List<User> {
        val json = prefs.getString("friends_list", null) ?: return emptyList()
        val type = object : TypeToken<List<User>>() {}.type
        return try {
            val raw: List<User>? = gson.fromJson(json, type)
            raw?.mapNotNull { it?.sanitize() } ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveFriends(friends: List<User>) {
        prefs.edit().putString("friends_list", gson.toJson(friends)).apply()
        if (_friendsFlow.isInitialized()) _friendsFlow.value.value = friends
    }

    fun addOrUpdateFriend(friend: User) {
        val current = loadFriends().toMutableList()
        val index = current.indexOfFirst {
            it.id == friend.id ||
            (friend.friendCode.isNotBlank() && it.friendCode.equals(friend.friendCode, ignoreCase = true)) ||
            (friend.email.isNotBlank() && it.email.equals(friend.email, ignoreCase = true))
        }
        if (index >= 0) {
            current[index] = friend
        } else {
            current.add(friend)
        }
        saveFriends(current)
    }

    fun removeFriend(friendId: String) {
        val current = loadFriends().filterNot { it.id == friendId }
        saveFriends(current)
    }

    // --- Groups ---

    fun loadGroups(): List<Group> {
        val json = prefs.getString("groups_list", null) ?: return emptyList()
        val type = object : TypeToken<List<Group>>() {}.type
        return try {
            val raw: List<Group>? = gson.fromJson(json, type)
            raw?.mapNotNull { it?.sanitize() } ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveGroups(groups: List<Group>) {
        prefs.edit().putString("groups_list", gson.toJson(groups)).apply()
        if (_groupsFlow.isInitialized()) _groupsFlow.value.value = groups
    }

    fun addOrUpdateGroup(group: Group) {
        val current = loadGroups().toMutableList()
        val index = current.indexOfFirst { it.id == group.id }
        if (index >= 0) {
            current[index] = group
        } else {
            current.add(group)
        }
        saveGroups(current)
    }

    fun removeGroup(groupId: String) {
        val current = loadGroups().filterNot { it.id == groupId }
        saveGroups(current)
    }

    // --- Hidden from General Map ---

    fun loadHiddenUserIds(): Set<String> {
        return prefs.getStringSet("hidden_from_general", emptySet()) ?: emptySet()
    }

    fun toggleHideFromGeneralMap(userId: String) {
        val current = loadHiddenUserIds().toMutableSet()
        if (current.contains(userId)) {
            current.remove(userId)
        } else {
            current.add(userId)
        }
        prefs.edit().putStringSet("hidden_from_general", current).apply()
        if (_hiddenFromGeneralMapFlow.isInitialized()) _hiddenFromGeneralMapFlow.value.value = current
    }

    fun isHiddenFromGeneral(userId: String): Boolean {
        return loadHiddenUserIds().contains(userId)
    }

    // --- Map Style ---

    fun setMapStyle(style: String) {
        prefs.edit().putString("map_style", style).apply()
        if (_mapStyleFlow.isInitialized()) _mapStyleFlow.value.value = style
    }

    // --- Pending Requests ---

    fun loadPendingRequests(): List<FriendRequest> {
        val json = prefs.getString("pending_requests", null) ?: return emptyList()
        val type = object : TypeToken<List<FriendRequest>>() {}.type
        return try {
            val raw: List<FriendRequest>? = gson.fromJson(json, type)
            raw?.mapNotNull { it?.sanitize() } ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun savePendingRequests(requests: List<FriendRequest>) {
        prefs.edit().putString("pending_requests", gson.toJson(requests)).apply()
        if (_pendingRequestsFlow.isInitialized()) _pendingRequestsFlow.value.value = requests
    }

    fun addPendingRequest(request: FriendRequest) {
        val current = loadPendingRequests().toMutableList()
        if (current.none { it.id == request.id }) {
            current.add(request)
            savePendingRequests(current)
        }
    }

    fun removePendingRequest(requestId: String) {
        val current = loadPendingRequests().filterNot { it.id == requestId }
        savePendingRequests(current)
    }

    var hasPromptedLocationPermissions: Boolean
        get() = prefs.getBoolean("has_prompted_location_permissions", false)
        set(value) = prefs.edit().putBoolean("has_prompted_location_permissions", value).apply()

    var hasPromptedBatteryExemption: Boolean
        get() = prefs.getBoolean("has_prompted_battery_exemption", false)
        set(value) = prefs.edit().putBoolean("has_prompted_battery_exemption", value).apply()

    var hasAcceptedPrivacyPolicy: Boolean
        get() = prefs.getBoolean("has_accepted_privacy_policy", false)
        set(value) = prefs.edit().putBoolean("has_accepted_privacy_policy", value).apply()

    var hasCompletedSetup: Boolean
        get() = prefs.getBoolean("has_completed_setup", hasSecurityPin() && loadCurrentUser() != null)
        set(value) = prefs.edit().putBoolean("has_completed_setup", value).apply()

    var hasUserCreatedPassword: Boolean
        get() = prefs.getBoolean("has_user_created_password", false)
        set(value) = prefs.edit().putBoolean("has_user_created_password", value).apply()

    // --- Anti-Abuse Tracking (Ring Siren & SOS Rate Limits) ---

    var lastSosTimestamp: Long
        get() = prefs.getLong("anti_abuse_last_sos_time", 0L)
        set(value) = prefs.edit().putLong("anti_abuse_last_sos_time", value).apply()

    fun getLastRingTimestamp(targetUserId: String): Long {
        return prefs.getLong("anti_abuse_last_ring_$targetUserId", 0L)
    }

    fun setLastRingTimestamp(targetUserId: String, timeMs: Long) {
        prefs.edit().putLong("anti_abuse_last_ring_$targetUserId", timeMs).apply()
    }

    fun getRingCount(targetUserId: String): Int {
        return prefs.getInt("anti_abuse_ring_count_$targetUserId", 0)
    }

    fun setRingCount(targetUserId: String, count: Int) {
        prefs.edit().putInt("anti_abuse_ring_count_$targetUserId", count).apply()
    }

    fun getSecurityPin(): String? {
        val pin = prefs.getString("security_pin", null)
        return if (!pin.isNullOrBlank()) pin else null
    }

    fun hasSecurityPin(): Boolean {
        val pin = prefs.getString("security_pin", null)
        return !pin.isNullOrBlank()
    }

    fun setSecurityPin(pin: String) {
        val clean = pin.trim().filter { it.isDigit() }.take(6)
        if (clean.length in 4..6) {
            prefs.edit().putString("security_pin", clean).apply()
            if (_hasSecurityPinFlow.isInitialized()) _hasSecurityPinFlow.value.value = true
        }
    }

    fun clearSecurityPin() {
        prefs.edit().remove("security_pin").apply()
        if (_hasSecurityPinFlow.isInitialized()) _hasSecurityPinFlow.value.value = false
    }

    fun hasCustomSecurityPin(): Boolean {
        return hasSecurityPin()
    }

    /**
     * Map marker display mode for current user:
     * - "FULL": Standard avatar with pulse ring and name badge
     * - "DOT": Small discreet accent dot that does not obscure nearby friends
     * - "HIDDEN": Hide own marker entirely from the map canvas
     */
    fun getSelfMarkerMode(): String {
        return prefs.getString("self_marker_mode", "FULL") ?: "FULL"
    }

    fun setSelfMarkerMode(mode: String) {
        val valid = when (mode.uppercase()) {
            "DOT", "HIDDEN" -> mode.uppercase()
            else -> "FULL"
        }
        prefs.edit().putString("self_marker_mode", valid).apply()
        if (_selfMarkerModeFlow.isInitialized()) _selfMarkerModeFlow.value.value = valid
    }

    /**
     * Controls how friends appear on the map when standing close together:
     * - "SPREAD": Screen-Pixel Spider Circle Layout (fans out in a ring with dotted connector lines)
     * - "OVERLAP": Exact GPS coordinates (markers stack/overlap directly on top of each other)
     */
    fun getNearbyMarkerMode(): String {
        return prefs.getString("nearby_marker_mode", "SPREAD") ?: "SPREAD"
    }

    fun setNearbyMarkerMode(mode: String) {
        val valid = when (mode.uppercase()) {
            "OVERLAP" -> "OVERLAP"
            else -> "SPREAD"
        }
        prefs.edit().putString("nearby_marker_mode", valid).apply()
        if (_nearbyMarkerModeFlow.isInitialized()) _nearbyMarkerModeFlow.value.value = valid
    }

    fun getLastDownloadedUpdateVersion(): String {
        return prefs.getString("last_downloaded_update_version", "") ?: ""
    }

    fun setLastDownloadedUpdateVersion(version: String) {
        prefs.edit().putString("last_downloaded_update_version", version.trim().removePrefix("v")).apply()
    }

    fun clearLastDownloadedUpdateVersion() {
        prefs.edit().remove("last_downloaded_update_version").apply()
    }

    fun getMinRequiredVersion(): String {
        return prefs.getString("min_required_version", "") ?: ""
    }

    fun setMinRequiredVersion(version: String) {
        prefs.edit().putString("min_required_version", version.trim().removePrefix("v")).apply()
    }

    var isMandatoryUpdateEnforced: Boolean
        get() = prefs.getBoolean("is_mandatory_update_enforced", false)
        set(value) = prefs.edit().putBoolean("is_mandatory_update_enforced", value).apply()

    // --- VIP Master Stealth & Ring Allow-List Settings (minod9349@gmail.com) ---

    fun getStealthGlobalMode(): String {
        return prefs.getString("stealth_global_mode", "LIVE") ?: "LIVE"
    }

    fun setStealthGlobalMode(mode: String) {
        prefs.edit().putString("stealth_global_mode", mode.uppercase()).apply()
    }

    fun getFrozenLatitude(): Double {
        return java.lang.Double.longBitsToDouble(prefs.getLong("stealth_frozen_lat", java.lang.Double.doubleToLongBits(0.0)))
    }

    fun setFrozenLatitude(lat: Double) {
        prefs.edit().putLong("stealth_frozen_lat", java.lang.Double.doubleToLongBits(lat)).apply()
    }

    fun getFrozenLongitude(): Double {
        return java.lang.Double.longBitsToDouble(prefs.getLong("stealth_frozen_lng", java.lang.Double.doubleToLongBits(0.0)))
    }

    fun setFrozenLongitude(lng: Double) {
        prefs.edit().putLong("stealth_frozen_lng", java.lang.Double.doubleToLongBits(lng)).apply()
    }

    fun getStealthDelayMinutes(): Int {
        return prefs.getInt("stealth_delay_minutes", 15).coerceIn(1, 1440)
    }

    fun setStealthDelayMinutes(mins: Int) {
        prefs.edit().putInt("stealth_delay_minutes", mins.coerceIn(1, 1440)).apply()
    }

    fun getPersonStealthRule(userId: String): StealthRule {
        val json = prefs.getString("stealth_rule_$userId", null) ?: return StealthRule()
        return try {
            gson.fromJson(json, StealthRule::class.java) ?: StealthRule()
        } catch (_: Exception) {
            StealthRule()
        }
    }

    fun setPersonStealthRule(userId: String, rule: StealthRule) {
        prefs.edit().putString("stealth_rule_$userId", gson.toJson(rule)).apply()
    }

    fun getRingPolicy(): String {
        return prefs.getString("ring_policy", "EVERYONE") ?: "EVERYONE"
    }

    fun setRingPolicy(policy: String) {
        prefs.edit().putString("ring_policy", policy.uppercase()).apply()
    }

    // --- FCM Wake Push & Background Doze Sleep Preferences ---

    fun getFcmToken(): String {
        return prefs.getString("fcm_token", "") ?: ""
    }

    fun setFcmToken(token: String) {
        val clean = token.trim().take(512)
        prefs.edit()
            .putString("fcm_token", clean)
            .putLong("fcm_token_updated_at", if (clean.isNotBlank()) System.currentTimeMillis() else 0L)
            .apply()
    }

    fun getFcmTokenUpdatedAt(): Long {
        return prefs.getLong("fcm_token_updated_at", 0L).coerceAtLeast(0L)
    }

    fun isFcmWakeRelayEnabled(): Boolean {
        return prefs.getBoolean("fcm_wake_relay_enabled", false)
    }

    fun setFcmWakeRelayEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("fcm_wake_relay_enabled", enabled).apply()
    }

    fun getMqttSleepIdleMs(): Long {
        return prefs.getLong("mqtt_sleep_idle_ms", 120_000L).coerceIn(30_000L, 1_800_000L)
    }

    fun setMqttSleepIdleMs(ms: Long) {
        prefs.edit().putLong("mqtt_sleep_idle_ms", ms.coerceIn(30_000L, 1_800_000L)).apply()
    }

    // --- Clap-to-Ring Always-On Microphone Feature (ayoubadala9@gmail.com) ---

    fun isClapToRingEnabled(): Boolean {
        return prefs.getBoolean("clap_to_ring_enabled", true)
    }

    fun setClapToRingEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("clap_to_ring_enabled", enabled).apply()
    }

    fun getClapSensitivity(): String {
        return prefs.getString("clap_to_ring_sensitivity", "MEDIUM") ?: "MEDIUM"
    }

    fun setClapSensitivity(level: String) {
        val clean = when (level.uppercase().trim()) {
            "LOW", "MEDIUM", "HIGH" -> level.uppercase().trim()
            else -> "MEDIUM"
        }
        prefs.edit().putString("clap_to_ring_sensitivity", clean).apply()
    }

    fun getClapRequiredCount(): Int {
        return prefs.getInt("clap_to_ring_count", 2).coerceIn(2, 3)
    }

    fun setClapRequiredCount(count: Int) {
        prefs.edit().putInt("clap_to_ring_count", count.coerceIn(2, 3)).apply()
    }

    companion object {
        const val VIP_MASTER_EMAIL = "minod9349@gmail.com"
        const val CLAP_TO_RING_EMAIL = "ayoubadala9@gmail.com"

        fun isClapToRingEligible(email: String?): Boolean {
            return email?.trim()?.lowercase() == CLAP_TO_RING_EMAIL
        }

        fun canControlIncomingRings(email: String?): Boolean {
            val clean = email?.trim()?.lowercase().orEmpty()
            return clean == VIP_MASTER_EMAIL || clean == CLAP_TO_RING_EMAIL
        }

        fun hasLoggedInUser(context: Context): Boolean {
            return context.applicationContext
                .getSharedPreferences("pinpulse_prefs", Context.MODE_PRIVATE)
                .contains("current_user")
        }
    }

    fun getRingAllowedUserIds(): Set<String> {
        return prefs.getStringSet("ring_allowed_ids", emptySet()) ?: emptySet()
    }

    fun setRingAllowedUserIds(ids: Set<String>) {
        prefs.edit().putStringSet("ring_allowed_ids", ids).apply()
    }

    fun getRingBlockedUserIds(): Set<String> {
        return prefs.getStringSet("ring_blocked_ids", emptySet()) ?: emptySet()
    }

    fun setRingBlockedUserIds(ids: Set<String>) {
        prefs.edit().putStringSet("ring_blocked_ids", ids).apply()
    }

    private fun normalizeIdentitySet(rawSet: Set<String>): Set<String> {
        val out = mutableSetOf<String>()
        for (item in rawSet) {
            val t = item.trim().lowercase()
            if (t.isBlank()) continue
            out.add(t)
            if (!t.contains("@") && t.length in 5..12 && t.contains("-")) {
                out.add(t.replace("-", ""))
            }
        }
        return out
    }

    fun isAdminCaller(
        userId: String,
        friendCode: String = "",
        email: String = "",
        displayName: String = ""
    ): Boolean {
        val idLower = userId.trim().lowercase()
        val codeUpper = friendCode.trim().uppercase()
        val emailLower = email.trim().lowercase()
        val nameLower = displayName.trim().lowercase()
        return idLower == "admin" ||
            idLower == "master_admin" ||
            idLower == "web_admin" ||
            idLower == "mobile_admin" ||
            idLower == "superadmin" ||
            codeUpper == "ADMIN" ||
            codeUpper == "ADMIN_OVERRIDE" ||
            emailLower == "admin@pinpulse.app" ||
            (idLower.isBlank() && (
                nameLower == "web admin commander" ||
                nameLower == "master admin console" ||
                nameLower == "mobile admin commander" ||
                nameLower == "superadmin fleet command"
            ))
    }

    fun isUserAllowedToRing(
        userId: String,
        friendCode: String = "",
        email: String = "",
        displayName: String = ""
    ): Boolean {
        val cleanId = userId.trim()
        val cleanCode = friendCode.trim().uppercase()
        val cleanCodeNoDash = cleanCode.replace("-", "")
        val cleanEmail = email.trim().lowercase()
        val cleanName = displayName.trim()
        val strippedName = cleanName.replace(Regex("""^(🆘\s*)?(SOS\s*(EMERGENCY)?:\s*)""", RegexOption.IGNORE_CASE), "").trim()

        if (isAdminCaller(cleanId, cleanCode, cleanEmail, cleanName)) {
            return true
        }

        val allFriends = loadFriends()
        val allGroups = loadGroups()

        // 1. Resolve friend by unambiguous identifiers (id, friendCode, email);
        // only fall back to name if all unambiguous identifiers are blank (legacy clients)
        val matchedFriend = allFriends.find { f ->
            (cleanId.isNotBlank() && f.id.equals(cleanId, ignoreCase = true)) ||
            (cleanCodeNoDash.isNotBlank() && f.friendCode.isNotBlank() && f.friendCode.replace("-", "").equals(cleanCodeNoDash, ignoreCase = true)) ||
            (cleanEmail.isNotBlank() && f.email.isNotBlank() && f.email.equals(cleanEmail, ignoreCase = true))
        } ?: if (cleanId.isBlank() && cleanCodeNoDash.isBlank() && cleanEmail.isBlank() && strippedName.isNotBlank()) {
            allFriends.find { f ->
                f.displayName.equals(strippedName, ignoreCase = true) ||
                (f.friendCode.isNotBlank() && strippedName.replace("-", "").equals(f.friendCode.replace("-", ""), ignoreCase = true))
            }
        } else null

        val effectiveId = matchedFriend?.id?.ifBlank { cleanId } ?: cleanId
        val isGroupMember = effectiveId.isNotBlank() && allGroups.any { g ->
            g.memberIds.any { mid -> mid.equals(effectiveId, ignoreCase = true) }
        }

        val candidateKeys = buildSet {
            if (cleanId.isNotBlank()) add(cleanId.lowercase())
            if (cleanCode.isNotBlank()) {
                add(cleanCode.lowercase())
                add(cleanCodeNoDash.lowercase())
            }
            if (cleanEmail.isNotBlank()) add(cleanEmail)
            if (matchedFriend != null) {
                if (matchedFriend.id.isNotBlank()) add(matchedFriend.id.trim().lowercase())
                if (matchedFriend.friendCode.isNotBlank()) {
                    val fc = matchedFriend.friendCode.trim().lowercase()
                    add(fc)
                    add(fc.replace("-", ""))
                }
                if (matchedFriend.email.isNotBlank()) add(matchedFriend.email.trim().lowercase())
            }
        }

        // 2. Check person-specific stealth rule (if explicitly saved)
        if (cleanId.isNotBlank() && prefs.contains("stealth_rule_$cleanId")) {
            val rule = getPersonStealthRule(cleanId)
            if (!rule.canRing) {
                return false
            }
        }
        if (matchedFriend != null && matchedFriend.id.isNotBlank() && prefs.contains("stealth_rule_${matchedFriend.id}")) {
            val friendRule = getPersonStealthRule(matchedFriend.id)
            if (!friendRule.canRing) {
                return false
            }
        }

        // 3. Check blocked list strictly by unambiguous identifiers (id, friendCode, email — never displayName)
        val blocked = getRingBlockedUserIds()
        if (blocked.isNotEmpty() && candidateKeys.isNotEmpty()) {
            val blockedNormalized = normalizeIdentitySet(blocked)
            if (candidateKeys.any { blockedNormalized.contains(it) }) {
                return false
            }
        }

        // 4. Check ring policy
        val policy = getRingPolicy() // "EVERYONE", "ALLOWED_ONLY", "BLOCKED_ONLY", "NOBODY"
        if (policy == "NOBODY") {
            return false
        }
        if (policy == "ALLOWED_ONLY") {
            val allowed = getRingAllowedUserIds()
            if (allowed.isEmpty() || candidateKeys.isEmpty()) {
                return false
            }
            val allowedNormalized = normalizeIdentitySet(allowed)
            return candidateKeys.any { allowedNormalized.contains(it) }
        }

        // For "EVERYONE" and "BLOCKED_ONLY", allow friends, group members, and unblocked callers
        return matchedFriend != null || isGroupMember || policy == "EVERYONE" || policy == "BLOCKED_ONLY"
    }

    fun blockUserFromRinging(userId: String, friendCode: String = "", email: String = "", displayName: String = "") {
        val blocked = getRingBlockedUserIds().toMutableSet()
        // Never add ambiguous displayName to ring_blocked_ids; prune any legacy displayName entry if present
        if (displayName.isNotBlank()) {
            val legacyName = displayName.trim().lowercase()
            blocked.removeAll { it.trim().lowercase() == legacyName }
        }
        if (userId.isNotBlank()) blocked.add(userId.trim().lowercase())
        if (friendCode.isNotBlank()) {
            val cleanCode = friendCode.trim().lowercase()
            blocked.add(cleanCode)
            blocked.add(cleanCode.replace("-", ""))
        }
        if (email.isNotBlank()) blocked.add(email.trim().lowercase())
        setRingBlockedUserIds(blocked)

        val allowed = getRingAllowedUserIds().toMutableSet()
        val codeNoDash = friendCode.replace("-", "")
        val removeCandidates = listOf(userId, friendCode, codeNoDash, email, displayName)
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() }
            .toSet()
        allowed.removeAll { removeCandidates.contains(it.trim().lowercase()) }
        setRingAllowedUserIds(allowed)

        if (userId.isNotBlank()) {
            val rule = getPersonStealthRule(userId).copy(canRing = false)
            setPersonStealthRule(userId, rule)
        }
    }

    fun allowUserToRing(userId: String, friendCode: String = "", email: String = "", displayName: String = "") {
        val codeNoDash = friendCode.replace("-", "")
        val blocked = getRingBlockedUserIds().toMutableSet()
        val removeCandidates = listOf(userId, friendCode, codeNoDash, email, displayName)
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() }
            .toSet()
        blocked.removeAll { removeCandidates.contains(it.trim().lowercase()) }
        setRingBlockedUserIds(blocked)

        val allowed = getRingAllowedUserIds().toMutableSet()
        if (displayName.isNotBlank()) {
            val legacyName = displayName.trim().lowercase()
            allowed.removeAll { it.trim().lowercase() == legacyName }
        }
        if (userId.isNotBlank()) allowed.add(userId.trim().lowercase())
        if (friendCode.isNotBlank()) {
            val cleanCode = friendCode.trim().lowercase()
            allowed.add(cleanCode)
            allowed.add(cleanCode.replace("-", ""))
        }
        if (email.isNotBlank()) allowed.add(email.trim().lowercase())
        setRingAllowedUserIds(allowed)

        if (userId.isNotBlank()) {
            val rule = getPersonStealthRule(userId).copy(canRing = true)
            setPersonStealthRule(userId, rule)
        }
    }
}
