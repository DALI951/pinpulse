package com.pinpulse.radar.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.pinpulse.radar.model.TrailPoint
import com.pinpulse.radar.model.User
import com.pinpulse.radar.util.ImageHelper
import kotlinx.coroutines.delay
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.io.File

// Native Google Hybrid Tile Source for OSMDroid
val GoogleHybridTileSource = object : OnlineTileSourceBase(
    "GoogleHybrid", 0, 20, 256, ".png",
    arrayOf(
        "https://mt0.google.com/vt/lyrs=y&",
        "https://mt1.google.com/vt/lyrs=y&",
        "https://mt2.google.com/vt/lyrs=y&",
        "https://mt3.google.com/vt/lyrs=y&"
    )
) {
    override fun getTileURLString(pMapTileIndex: Long): String {
        val z = MapTileIndex.getZoom(pMapTileIndex)
        val x = MapTileIndex.getX(pMapTileIndex)
        val y = MapTileIndex.getY(pMapTileIndex)
        return "${baseUrl}x=$x&y=$y&z=$z"
    }
}

// Native Google Satellite Tile Source for OSMDroid
val GoogleSatelliteTileSource = object : OnlineTileSourceBase(
    "GoogleSatellite", 0, 20, 256, ".png",
    arrayOf(
        "https://mt0.google.com/vt/lyrs=s&",
        "https://mt1.google.com/vt/lyrs=s&",
        "https://mt2.google.com/vt/lyrs=s&",
        "https://mt3.google.com/vt/lyrs=s&"
    )
) {
    override fun getTileURLString(pMapTileIndex: Long): String {
        val z = MapTileIndex.getZoom(pMapTileIndex)
        val x = MapTileIndex.getX(pMapTileIndex)
        val y = MapTileIndex.getY(pMapTileIndex)
        return "${baseUrl}x=$x&y=$y&z=$z"
    }
}

@Composable
fun MapViewComponent(
    visibleUsers: List<User>,
    currentUserId: String?,
    mapStyle: String,
    selfMarkerMode: String = "FULL",
    nearbyMarkerMode: String = "SPREAD",
    userTrails: Map<String, List<TrailPoint>> = emptyMap(),
    selectedPersonId: String? = null,
    onAvatarClick: (String) -> Unit,
    onMapClick: () -> Unit,
    centerTarget: User? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Initialize OSMDroid native configuration
    remember {
        Configuration.getInstance().apply {
            userAgentValue = context.packageName
            osmdroidBasePath = File(context.cacheDir, "osmdroid")
            osmdroidTileCache = File(context.cacheDir, "osmdroid/tiles")
        }
    }

    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    var hasAutoCentered by remember { mutableStateOf(false) }

    val currentOnAvatarClick by rememberUpdatedState(onAvatarClick)
    var mapMotionTick by remember { mutableStateOf(0) }
    var debouncedMotionTick by remember { mutableStateOf(0) }
    val currentOnMapClick by rememberUpdatedState(onMapClick)
    val currentNearbyMode by rememberUpdatedState(nearbyMarkerMode)
    val currentUserCount by rememberUpdatedState(visibleUsers.size)

    // Debounce pan/zoom spider-ring recalculations so smooth gestures don't rebuild overlays 60x/sec
    LaunchedEffect(mapMotionTick) {
        if (mapMotionTick == 0) return@LaunchedEffect
        delay(120L)
        debouncedMotionTick = mapMotionTick
    }

    // Manage native MapView lifecycle
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapViewRef?.onResume()
                Lifecycle.Event.ON_PAUSE -> mapViewRef?.onPause()
                Lifecycle.Event.ON_DESTROY -> mapViewRef?.onDetach()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapViewRef?.onDetach()
        }
    }

    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = { ctx ->
            MapView(ctx).apply {
                setMultiTouchControls(true)
                isTilesScaledToDpi = true
                minZoomLevel = 3.0
                maxZoomLevel = 20.0
                zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)

                // Default style: OpenStreetMap Mapnik
                setTileSource(TileSourceFactory.MAPNIK)
                controller.setZoom(15.0)
                controller.setCenter(GeoPoint(36.8065, 10.1815))

                // Single tap on map background dismisses detail sheets
                val clickEventsOverlay = MapEventsOverlay(object : MapEventsReceiver {
                    override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean {
                        currentOnMapClick()
                        return true
                    }
                    override fun longPressHelper(p: GeoPoint?): Boolean = false
                })
                overlays.add(0, clickEventsOverlay)

                addMapListener(object : MapListener {
                    override fun onScroll(event: ScrollEvent?): Boolean {
                        if (currentNearbyMode.equals("SPREAD", ignoreCase = true) && currentUserCount > 1) {
                            mapMotionTick++
                        }
                        return false
                    }
                    override fun onZoom(event: ZoomEvent?): Boolean {
                        if (currentNearbyMode.equals("SPREAD", ignoreCase = true) && currentUserCount > 1) {
                            mapMotionTick++
                        }
                        return false
                    }
                })

                addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    mapMotionTick++
                }

                mapViewRef = this
            }
        }
    )

    // Switch native tile sources when mapStyle changes
    LaunchedEffect(mapViewRef, mapStyle) {
        val mapView = mapViewRef ?: return@LaunchedEffect
        val tileSource = when (mapStyle) {
            "satellite" -> GoogleSatelliteTileSource
            "hybrid" -> GoogleHybridTileSource
            else -> TileSourceFactory.MAPNIK
        }
        mapView.setTileSource(tileSource)
        mapView.invalidate()
    }

    // Sync native user markers and 15-minute movement trails
    LaunchedEffect(mapViewRef, visibleUsers, currentUserId, selfMarkerMode, nearbyMarkerMode, userTrails, selectedPersonId, debouncedMotionTick) {
        val mapView = mapViewRef ?: return@LaunchedEffect
        val density = context.resources.displayMetrics.density
        val now = System.currentTimeMillis()
        val trailCutoff = now - (15 * 60 * 1000L)

        // Keep the click overlay at index 0, remove other overlays
        val eventsOverlay = mapView.overlays.firstOrNull { it is MapEventsOverlay }
        mapView.overlays.clear()
        eventsOverlay?.let { mapView.overlays.add(it) }

        // 1. Draw 15-minute glowing breadcrumb movement trails beneath user markers
        visibleUsers.forEach { user ->
            if (user.latitude == 0.0 && user.longitude == 0.0) return@forEach
            val isSelf = (user.id == currentUserId)
            if (isSelf && selfMarkerMode.equals("HIDDEN", ignoreCase = true)) return@forEach

            val shouldShowTrail = (user.id == selectedPersonId) || (user.speedKmh > 5f)
            if (!shouldShowTrail) return@forEach

            val recentPoints = (userTrails[user.id] ?: emptyList())
                .filter { it.timestamp >= trailCutoff && (it.latitude != 0.0 || it.longitude != 0.0) }

            val geoPoints = recentPoints.map { GeoPoint(it.latitude, it.longitude) }.toMutableList()
            val currentGeo = GeoPoint(user.latitude, user.longitude)
            if (geoPoints.isEmpty() || geoPoints.last().distanceToAsDouble(currentGeo) > 2.0) {
                geoPoints.add(currentGeo)
            }

            if (geoPoints.size >= 2) {
                // Outer glowing halo line
                val glowLine = Polyline(mapView).apply {
                    setPoints(geoPoints)
                    infoWindow = null
                    outlinePaint.apply {
                        isAntiAlias = true
                        color = if (isSelf) 0x443B82F6.toInt() else 0x4410B981.toInt()
                        strokeWidth = 11f * density
                        style = Paint.Style.STROKE
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                    }
                }
                mapView.overlays.add(glowLine)

                // Crisp inner dashed breadcrumb line
                val coreLine = Polyline(mapView).apply {
                    setPoints(geoPoints)
                    infoWindow = null
                    outlinePaint.apply {
                        isAntiAlias = true
                        color = if (isSelf) 0xEE60A5FA.toInt() else 0xEE34D399.toInt()
                        strokeWidth = 4f * density
                        style = Paint.Style.STROKE
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                        pathEffect = DashPathEffect(floatArrayOf(14f * density, 9f * density), 0f)
                    }
                }
                mapView.overlays.add(coreLine)

                // Breadcrumb waypoint dots along the path
                val crumbIcon = BitmapDrawable(context.resources, createBreadcrumbDotBitmap(context, isSelf))
                geoPoints.dropLast(1).takeLast(25).forEach { pt ->
                    val crumbMarker = Marker(mapView).apply {
                        position = pt
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                        infoWindow = null
                        icon = crumbIcon
                        setOnMarkerClickListener { _, _ ->
                            currentOnAvatarClick(user.id)
                            true
                        }
                    }
                    mapView.overlays.add(crumbMarker)
                }
            }
        }

        // 2. Draw user markers with Screen-Pixel Spider Circle Layout to prevent any visual overlap/clutter
        val proj = mapView.projection
        val hasProjection = (proj != null && mapView.width > 0 && mapView.height > 0)

        // Filter valid candidates to display
        val candidateUsers = visibleUsers.filter { user ->
            if (user.latitude == 0.0 && user.longitude == 0.0) return@filter false
            val isSelf = (user.id == currentUserId)
            if (isSelf && selfMarkerMode.equals("HIDDEN", ignoreCase = true)) return@filter false
            true
        }

        fun getMarkerIcon(user: User, isSelf: Boolean, isDotMode: Boolean): BitmapDrawable {
            return if (isDotMode) {
                BitmapDrawable(context.resources, createSelfDotBitmap(context, user.isLive))
            } else {
                BitmapDrawable(
                    context.resources,
                    createMarkerBitmap(
                        context = context,
                        userId = user.id,
                        name = user.displayName,
                        avatarBase64 = user.avatarBase64,
                        statusMessage = user.statusMessage,
                        batteryPercent = user.batteryPercent,
                        isCharging = user.isCharging,
                        isSelf = isSelf,
                        isLive = user.isLive,
                        isGpsEnabled = user.isGpsEnabled,
                        onAvatarLoaded = { mapView.postInvalidate() }
                    )
                )
            }
        }

        val isSpreadMode = nearbyMarkerMode.equals("SPREAD", ignoreCase = true)
        if (hasProjection && proj != null && isSpreadMode) {
            val screenPt = Point()
            val mappedItems = candidateUsers.map { user ->
                val isSelf = (user.id == currentUserId)
                val isDotMode = isSelf && selfMarkerMode.equals("DOT", ignoreCase = true)
                val originalGeo = GeoPoint(user.latitude, user.longitude)
                proj.toPixels(originalGeo, screenPt)
                MarkerClusterItem(
                    user = user,
                    isSelf = isSelf,
                    isDotMode = isDotMode,
                    originalGeo = originalGeo,
                    screenX = screenPt.x.toFloat(),
                    screenY = screenPt.y.toFloat()
                )
            }

            // Cluster based on screen pixel proximity (not geographical distance)
            val overlapThresholdPx = 58f * density
            val assigned = mutableSetOf<String>()
            val clusterGroups = mutableListOf<MutableList<MarkerClusterItem>>()

            for (i in mappedItems.indices) {
                val itemI = mappedItems[i]
                if (assigned.contains(itemI.user.id)) continue
                val group = mutableListOf(itemI)
                assigned.add(itemI.user.id)

                var g = 0
                while (g < group.size) {
                    val currentMember = group[g]
                    for (j in mappedItems.indices) {
                        val candidate = mappedItems[j]
                        if (assigned.contains(candidate.user.id)) continue
                        val dx = currentMember.screenX - candidate.screenX
                        val dy = currentMember.screenY - candidate.screenY
                        val dist = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                        if (dist < overlapThresholdPx) {
                            group.add(candidate)
                            assigned.add(candidate.user.id)
                        }
                    }
                    g++
                }
                clusterGroups.add(group)
            }

            clusterGroups.forEach { group ->
                if (group.size == 1) {
                    // Single user - no screen overlap, place directly at original GPS position
                    val item = group[0]
                    val markerIcon = getMarkerIcon(item.user, item.isSelf, item.isDotMode)
                    val marker = Marker(mapView).apply {
                        position = item.originalGeo
                        setAnchor(Marker.ANCHOR_CENTER, if (item.isDotMode) Marker.ANCHOR_CENTER else 0.50f)
                        infoWindow = null
                        icon = markerIcon
                        setOnMarkerClickListener { _, _ ->
                            currentOnAvatarClick(item.user.id)
                            true
                        }
                    }
                    mapView.overlays.add(marker)
                } else {
                    // Multiple overlapping users on screen! Form a circle around their center screen pixel
                    var cx = 0f
                    var cy = 0f
                    group.forEach {
                        cx += it.screenX
                        cy += it.screenY
                    }
                    cx /= group.size
                    cy /= group.size

                    val n = group.size
                    // Calculate circle radius depending on number of overlapping users
                    val minRadiusPx = 52f * density
                    val dynamicRadiusPx = (n * 55f * density) / (2f * Math.PI.toFloat())
                    val radiusPx = maxOf(minRadiusPx, dynamicRadiusPx)

                    group.forEachIndexed { k, item ->
                        val angle = (2.0 * Math.PI * k / n) - (Math.PI / 2.0)
                        val spiderX = (cx + radiusPx * Math.cos(angle)).toInt()
                        val spiderY = (cy + radiusPx * Math.sin(angle)).toInt()

                        val spiderGeo = proj.fromPixels(spiderX, spiderY).let {
                            GeoPoint(it.latitude, it.longitude)
                        }

                        // Dotted connector leg from original coordinates to circle position
                        val legLine = Polyline(mapView).apply {
                            setPoints(listOf(item.originalGeo, spiderGeo))
                            infoWindow = null
                            outlinePaint.apply {
                                isAntiAlias = true
                                color = if (item.isSelf) 0xAA3B82F6.toInt() else 0xAA10B981.toInt()
                                strokeWidth = 2f * density
                                style = Paint.Style.STROKE
                                pathEffect = DashPathEffect(floatArrayOf(6f * density, 5f * density), 0f)
                            }
                        }
                        mapView.overlays.add(legLine)

                        val markerIcon = getMarkerIcon(item.user, item.isSelf, item.isDotMode)
                        val marker = Marker(mapView).apply {
                            position = spiderGeo
                            setAnchor(Marker.ANCHOR_CENTER, if (item.isDotMode) Marker.ANCHOR_CENTER else 0.50f)
                            infoWindow = null
                            icon = markerIcon
                            setOnMarkerClickListener { _, _ ->
                                currentOnAvatarClick(item.user.id)
                                true
                            }
                        }
                        mapView.overlays.add(marker)
                    }
                }
            }
        } else {
            // Fallback before projection is laid out
            candidateUsers.forEach { user ->
                val isSelf = (user.id == currentUserId)
                val isDotMode = isSelf && selfMarkerMode.equals("DOT", ignoreCase = true)
                val markerIcon = getMarkerIcon(user, isSelf, isDotMode)
                val marker = Marker(mapView).apply {
                    position = GeoPoint(user.latitude, user.longitude)
                    setAnchor(Marker.ANCHOR_CENTER, if (isDotMode) Marker.ANCHOR_CENTER else 0.50f)
                    infoWindow = null
                    icon = markerIcon
                    setOnMarkerClickListener { _, _ ->
                        currentOnAvatarClick(user.id)
                        true
                    }
                }
                mapView.overlays.add(marker)
            }
        }

        // Auto-center on self on first GPS fix
        if (!hasAutoCentered) {
            val self = visibleUsers.find { it.id == currentUserId }
            if (self != null && (self.latitude != 0.0 || self.longitude != 0.0)) {
                mapView.controller.animateTo(GeoPoint(self.latitude, self.longitude), 16.0, 800L)
                hasAutoCentered = true
            }
        }

        mapView.invalidate()
    }

    // Animate to target person when explicitly selected
    LaunchedEffect(mapViewRef, centerTarget) {
        val mapView = mapViewRef ?: return@LaunchedEffect
        val target = centerTarget ?: return@LaunchedEffect
        if (target.latitude != 0.0 || target.longitude != 0.0) {
            mapView.controller.animateTo(GeoPoint(target.latitude, target.longitude), 16.5, 900L)
        }
    }
}

private val markerBitmapCache = LruCache<String, Bitmap>(48)

private fun createBreadcrumbDotBitmap(context: Context, isSelf: Boolean): Bitmap {
    val density = context.resources.displayMetrics.density
    val cacheKey = "crumb_${isSelf}_${(density * 10).toInt()}"
    markerBitmapCache.get(cacheKey)?.let { if (!it.isRecycled) return it }
    val size = (10 * density).toInt().coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val center = size / 2f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    paint.style = Paint.Style.FILL
    paint.color = if (isSelf) 0xDD3B82F6.toInt() else 0xDD10B981.toInt()
    canvas.drawCircle(center, center, 3.2f * density, paint)

    paint.style = Paint.Style.STROKE
    paint.color = Color.WHITE
    paint.strokeWidth = 1.2f * density
    canvas.drawCircle(center, center, 3.2f * density, paint)

    markerBitmapCache.put(cacheKey, bitmap)
    return bitmap
}

private fun createSelfDotBitmap(context: Context, isLive: Boolean): Bitmap {
    val density = context.resources.displayMetrics.density
    val cacheKey = "selfdot_${isLive}_${(density * 10).toInt()}"
    markerBitmapCache.get(cacheKey)?.let { if (!it.isRecycled) return it }
    val size = (24 * density).toInt().coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val center = size / 2f

    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Outer subtle glow halo
    paint.style = Paint.Style.FILL
    paint.color = if (isLive) 0x553B82F6.toInt() else 0x3364748B.toInt()
    canvas.drawCircle(center, center, (center - (1f * density)).coerceAtLeast(1f), paint)

    // Solid core dot
    paint.color = if (isLive) 0xFF3B82F6.toInt() else 0xFF64748B.toInt()
    canvas.drawCircle(center, center, 6.5f * density, paint)

    // Crisp white border
    paint.color = Color.WHITE
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 2f * density
    canvas.drawCircle(center, center, 6.5f * density, paint)

    markerBitmapCache.put(cacheKey, bitmap)
    return bitmap
}

private fun createMarkerBitmap(
    context: Context,
    userId: String,
    name: String,
    avatarBase64: String?,
    statusMessage: String?,
    batteryPercent: Int,
    isCharging: Boolean,
    isSelf: Boolean,
    isLive: Boolean,
    isGpsEnabled: Boolean = true,
    onAvatarLoaded: (() -> Unit)? = null
): Bitmap {
    val density = context.resources.displayMetrics.density
    val avatarHash = avatarBase64?.hashCode() ?: 0
    val cacheKey = "m_${userId}_${name}_${avatarHash}_${statusMessage.orEmpty()}_${batteryPercent}_${isCharging}_${isSelf}_${isLive}_${isGpsEnabled}_${(density * 10).toInt()}"
    markerBitmapCache.get(cacheKey)?.let { if (!it.isRecycled) return it }

    val width = (146 * density).toInt()
    val height = (124 * density).toInt()
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)

    val centerX = width / 2f
    val avatarRadius = 21 * density
    // Place avatar center at 50% of bitmap height so Marker anchor (0.5, 0.5) aligns with exact GPS coordinates
    val avatarCenterY = height * 0.50f

    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    // 0. Floating Quick Status Bubble ABOVE the avatar (or automatic "📍 GPS OFF" indicator when GPS switch is off)
    val rawStatus = statusMessage?.trim().orEmpty()
    val cleanStatus = when {
        !isGpsEnabled && rawStatus.isEmpty() -> "📍 GPS OFF • Last Spot"
        !isGpsEnabled && rawStatus.isNotEmpty() -> "📍 GPS OFF • $rawStatus"
        else -> rawStatus
    }
    if (cleanStatus.isNotEmpty()) {
        paint.style = Paint.Style.FILL
        paint.textSize = 9.5f * density
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textAlign = Paint.Align.CENTER

        val statusPadH = 7f * density
        val statusPadV = 3f * density
        val maxStatusWidth = width.toFloat() - (6f * density)
        val rawStatusTextWidth = paint.measureText(cleanStatus)
        val statusBubbleWidth = (rawStatusTextWidth + statusPadH * 2).coerceAtMost(maxStatusWidth)
        val statusBubbleHeight = (paint.descent() - paint.ascent()) + (statusPadV * 2)

        val statusBubbleBottom = (avatarCenterY - avatarRadius - (6.5f * density)).coerceAtLeast(statusBubbleHeight + 2f)
        val statusBubbleTop = statusBubbleBottom - statusBubbleHeight
        val statusRect = RectF(
            centerX - (statusBubbleWidth / 2f),
            statusBubbleTop,
            centerX + (statusBubbleWidth / 2f),
            statusBubbleBottom
        )

        // Speech bubble background
        paint.color = 0xF20F172A.toInt()
        paint.style = Paint.Style.FILL
        canvas.drawRoundRect(statusRect, 9f * density, 9f * density, paint)

        // Small pointer triangle pointing down to the avatar
        val pointerPath = Path().apply {
            moveTo(centerX - (4f * density), statusBubbleBottom)
            lineTo(centerX + (4f * density), statusBubbleBottom)
            lineTo(centerX, statusBubbleBottom + (4f * density))
            close()
        }
        canvas.drawPath(pointerPath, paint)

        // Speech bubble border
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.2f * density
        paint.color = when {
            !isGpsEnabled -> 0xEEF59E0B.toInt() // Amber warning border when GPS is off
            isSelf -> 0xCC3B82F6.toInt()
            else -> 0xCC10B981.toInt()
        }
        canvas.drawRoundRect(statusRect, 9f * density, 9f * density, paint)

        // Status text
        paint.style = Paint.Style.FILL
        paint.color = if (!isGpsEnabled) 0xFFFBBF24.toInt() else 0xFFFDE68A.toInt()
        val statusTextY = statusRect.centerY() - ((paint.descent() + paint.ascent()) / 2f)
        val elidedStatus = TextUtils.ellipsize(
            cleanStatus,
            TextPaint(paint),
            statusBubbleWidth - (statusPadH * 2f),
            TextUtils.TruncateAt.END
        ).toString()
        canvas.drawText(elidedStatus, centerX, statusTextY, paint)
    }

    // 1. Live pulse glow ring
    if (isLive) {
        paint.color = when {
            !isGpsEnabled -> 0x55F59E0B.toInt()
            isSelf -> 0x663B82F6.toInt()
            else -> 0x6610B981.toInt()
        }
        paint.style = Paint.Style.FILL
        canvas.drawCircle(centerX, avatarCenterY, avatarRadius + (5.5f * density), paint)
    }

    // 2. Avatar background or decoded photo (supports Base64 data URIs and HTTP URLs)
    val avatarBitmap = ImageHelper.getOrDecodeBitmap(context, avatarBase64, onAvatarLoaded)
    if (avatarBitmap != null) {
        val scaled = Bitmap.createScaledBitmap(avatarBitmap, (avatarRadius * 2).toInt(), (avatarRadius * 2).toInt(), true)
        val shader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val matrix = Matrix().apply {
            setTranslate(centerX - avatarRadius, avatarCenterY - avatarRadius)
        }
        shader.setLocalMatrix(matrix)
        paint.shader = shader
        paint.style = Paint.Style.FILL
        canvas.drawCircle(centerX, avatarCenterY, avatarRadius, paint)
        paint.shader = null
    } else {
        paint.color = 0xFF1E293B.toInt() // Slate 800
        paint.style = Paint.Style.FILL
        canvas.drawCircle(centerX, avatarCenterY, avatarRadius, paint)

        paint.color = Color.WHITE
        paint.textSize = 16.5f * density
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textAlign = Paint.Align.CENTER
        val initial = name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        val textY = avatarCenterY - ((paint.descent() + paint.ascent()) / 2)
        canvas.drawText(initial, centerX, textY, paint)
    }

    // 3. Colored border ring around avatar
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 3 * density
    paint.color = when {
        !isGpsEnabled -> 0xFFF59E0B.toInt() // Amber when GPS is off
        isSelf -> 0xFF3B82F6.toInt()
        isLive -> 0xFF10B981.toInt()
        else -> 0xFF64748B.toInt()
    }
    canvas.drawCircle(centerX, avatarCenterY, avatarRadius, paint)

    // 4. Pill badge with Name and live Battery %
    val label = buildString {
        if (isSelf) append("$name (You)") else append(name)
        append(" ($batteryPercent%${if (isCharging) " ⚡" else ""})")
    }

    paint.style = Paint.Style.FILL
    paint.textSize = 10 * density
    paint.typeface = Typeface.DEFAULT_BOLD
    paint.textAlign = Paint.Align.CENTER

    val textWidth = paint.measureText(label)
    val pillPaddingH = 7 * density
    val pillPaddingV = 3.5f * density
    val pillHeight = (paint.descent() - paint.ascent()) + (pillPaddingV * 2)
    val pillWidth = (textWidth + (pillPaddingH * 2)).coerceAtMost(width.toFloat() - (4 * density))
    val pillTop = avatarCenterY + avatarRadius + (3.5f * density)
    val pillRect = RectF(
        centerX - (pillWidth / 2f),
        pillTop,
        centerX + (pillWidth / 2f),
        pillTop + pillHeight
    )

    // Pill background
    paint.color = 0xEA0F172A.toInt() // Dark Navy 92%
    paint.style = Paint.Style.FILL
    canvas.drawRoundRect(pillRect, 8 * density, 8 * density, paint)

    // Pill border
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 1 * density
    paint.color = if (isSelf) 0x883B82F6.toInt() else 0x33FFFFFF.toInt()
    canvas.drawRoundRect(pillRect, 8 * density, 8 * density, paint)

    // Pill text
    paint.style = Paint.Style.FILL
    paint.color = if (isSelf) 0xFF93C5FD.toInt() else 0xFFF8FAFC.toInt()
    val pillTextY = pillRect.centerY() - ((paint.descent() + paint.ascent()) / 2)
    val elided = TextUtils.ellipsize(
        label,
        TextPaint(paint),
        pillWidth - (pillPaddingH * 2),
        TextUtils.TruncateAt.END
    ).toString()
    canvas.drawText(elided, centerX, pillTextY, paint)

    if (avatarBitmap != null || avatarBase64.isNullOrBlank()) {
        markerBitmapCache.put(cacheKey, bitmap)
    }
    return bitmap
}

private data class MarkerClusterItem(
    val user: User,
    val isSelf: Boolean,
    val isDotMode: Boolean,
    val originalGeo: GeoPoint,
    val screenX: Float,
    val screenY: Float
)
