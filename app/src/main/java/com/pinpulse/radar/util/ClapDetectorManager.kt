package com.pinpulse.radar.util

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.pinpulse.radar.data.AppPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class ClapDetectorStatus(
    val isListening: Boolean = false,
    val hasMicPermission: Boolean = false,
    val isEnabled: Boolean = true,
    val sensitivity: String = "MEDIUM",
    val requiredClaps: Int = 2,
    val pendingClapCount: Int = 0,
    val lastClapAtMs: Long = 0L,
    val lastTriggerAtMs: Long = 0L,
    val lastDebugHint: String = "",
    val lastError: String? = null
)

/**
 * Spectral + Envelope Hand-Clap Detector exclusively for ayoubadala9@gmail.com.
 *
 * Uses a 256-point Radix-2 FFT on 16 kHz PCM frames (16 ms window, 62.5 Hz/bin) to
 * isolate genuine hand claps and eliminate random false triggers from speech, TV,
 * breathing, table bumps, pocket rustling, and doors:
 *  1. High-pass + spectral band ratio: hand claps concentrate energy in 1.0–4.5 kHz,
 *     while voice, thuds, footsteps, and doors dominate 100–650 Hz.
 *  2. Sharp percussive transient: sudden RMS jump vs pre-clap baseline + high crest factor.
 *  3. Fast exponential decay: energy drops quickly after the snap (<= 110 ms peak burst)
 *     followed by a quiet valley before the next clap.
 *  4. Rhythm & consistency check: consecutive claps must fall within 180–850 ms of each other,
 *     with quiet frames between them and similar loudness (amplitude ratio within 0.28..3.5x).
 */
object ClapDetectorManager {
    private const val TAG = "ClapDetectorManager"
    private const val SAMPLE_RATE = 16_000
    private const val FFT_SIZE = 256          // 16 ms frame, 62.5 Hz per bin
    private const val HOP_SAMPLES = 256       // Non-overlapping 16 ms frames (ultra-low CPU)
    private const val READ_BATCH_FRAMES = 4   // Batch 4 frames (64 ms) per JNI read -> 4x fewer CPU wakeups!
    private const val READ_BATCH_SAMPLES = HOP_SAMPLES * READ_BATCH_FRAMES

    // Frequency bin ranges at 16 kHz / 256 = 62.5 Hz per bin
    private const val LOW_BIN_START = 2       // 125 Hz
    private const val LOW_BIN_END = 10        // 625 Hz (voice fundamentals, bumps, doors)
    private const val CLAP_BIN_START = 16     // 1000 Hz
    private const val CLAP_BIN_END = 72       // 4500 Hz (signature hand-clap snap band)
    private const val HISS_BIN_START = 88     // 5500 Hz
    private const val HISS_BIN_END = 120      // 7500 Hz (sibilance "sss", cloth rustle, keys)

    // Timing constants
    private const val WARMUP_MS = 1_200L      // Ignore first 1.2s while mic hardware stabilizes
    private const val MIN_CLAP_GAP_MS = 180L
    private const val MAX_CLAP_GAP_MS = 850L  // Tight natural double/triple clap rhythm
    private const val MAX_BURST_MS = 115L     // Real clap burst is <= ~100 ms above threshold
    private const val MIN_QUIET_VALLEY_FRAMES = 3 // >= 48 ms of quiet between claps
    private const val TRIGGER_COOLDOWN_MS = 4_500L
    private const val POST_SIREN_QUIET_MS = 3_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()

    // Precomputed Hann window and FFT twiddle tables (zero allocation per frame)
    private val hannWindow = DoubleArray(FFT_SIZE) { i ->
        0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1)))
    }
    private val bitReverse = IntArray(FFT_SIZE).apply {
        val bits = 8 // log2(256)
        for (i in 0 until FFT_SIZE) {
            var x = i
            var r = 0
            repeat(bits) {
                r = (r shl 1) or (x and 1)
                x = x shr 1
            }
            this[i] = r
        }
    }

    @Volatile
    private var listenerJob: Job? = null

    // Cached config fields updated in refresh() so the 16ms audio loop NEVER instantiates AppPreferences or Gson!
    @Volatile
    private var cachedEligible: Boolean = false

    @Volatile
    private var cachedEnabled: Boolean = false

    @Volatile
    private var cachedHasMicPerm: Boolean = false

    @Volatile
    private var cachedSensitivity: String = "MEDIUM"

    @Volatile
    private var cachedRequiredClaps: Int = 2

    private val _status = MutableStateFlow(ClapDetectorStatus())
    val status: StateFlow<ClapDetectorStatus> = _status.asStateFlow()

    fun hasMicrophonePermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun shouldListen(context: Context): Boolean {
        val appCtx = context.applicationContext
        val prefs = AppPreferences(appCtx)
        val user = prefs.loadCurrentUser()
        val eligible = AppPreferences.isClapToRingEligible(user?.email)
        val enabled = prefs.isClapToRingEnabled()
        val hasPerm = hasMicrophonePermission(appCtx)
        cachedEligible = eligible
        cachedEnabled = enabled
        cachedHasMicPerm = hasPerm
        cachedSensitivity = prefs.getClapSensitivity()
        cachedRequiredClaps = prefs.getClapRequiredCount()
        return eligible && enabled && hasPerm
    }

    fun refresh(context: Context) {
        val appCtx = context.applicationContext
        val prefs = AppPreferences(appCtx)
        val user = prefs.loadCurrentUser()
        val eligible = AppPreferences.isClapToRingEligible(user?.email)
        val enabled = prefs.isClapToRingEnabled()
        val hasPerm = hasMicrophonePermission(appCtx)
        val sensitivity = prefs.getClapSensitivity()
        val requiredClaps = prefs.getClapRequiredCount()

        cachedEligible = eligible
        cachedEnabled = enabled
        cachedHasMicPerm = hasPerm
        cachedSensitivity = sensitivity
        cachedRequiredClaps = requiredClaps

        if (!eligible || !enabled) {
            stop()
            _status.value = _status.value.copy(
                isListening = false,
                hasMicPermission = hasPerm,
                isEnabled = enabled,
                sensitivity = sensitivity,
                requiredClaps = requiredClaps,
                pendingClapCount = 0,
                lastError = null
            )
            return
        }

        if (!hasPerm) {
            stop()
            _status.value = _status.value.copy(
                isListening = false,
                hasMicPermission = false,
                isEnabled = true,
                sensitivity = sensitivity,
                requiredClaps = requiredClaps,
                pendingClapCount = 0,
                lastError = "Microphone permission required"
            )
            return
        }

        _status.value = _status.value.copy(
            hasMicPermission = true,
            isEnabled = true,
            sensitivity = sensitivity,
            requiredClaps = requiredClaps
        )
        startIfNeeded(appCtx)
    }

    private fun startIfNeeded(appContext: Context) {
        synchronized(stateLock) {
            if (listenerJob?.isActive == true) return
            listenerJob = scope.launch {
                runDetectionLoop(appContext)
            }
        }
    }

    fun stop() {
        synchronized(stateLock) {
            listenerJob?.cancel()
            listenerJob = null
        }
        _status.value = _status.value.copy(isListening = false, pendingClapCount = 0)
    }

    private data class SensitivityProfile(
        val minPeak: Double,            // Minimum raw 16-bit PCM peak (0..32767)
        val minClapBandRms: Double,     // Minimum 1–4.5 kHz band magnitude
        val attackJumpRatio: Double,    // Clap band energy must jump >= X * adaptive floor
        val minClapToLowRatio: Double,  // 1–4.5 kHz / 125–625 Hz energy ratio (rejects voice/thuds)
        val maxHissToClapRatio: Double, // Rejects pure high hiss ("sss"/keys/cloth)
        val minCrestFactor: Double      // peak / frameRms (rejects flat steady loud audio)
    )

    private fun profileFor(level: String): SensitivityProfile {
        return when (level.uppercase()) {
            "HIGH" -> SensitivityProfile(
                minPeak = 4_200.0,
                minClapBandRms = 900.0,
                attackJumpRatio = 4.8,
                minClapToLowRatio = 0.72,
                maxHissToClapRatio = 1.45,
                minCrestFactor = 2.4
            )
            "LOW" -> SensitivityProfile(
                minPeak = 10_500.0,
                minClapBandRms = 2_400.0,
                attackJumpRatio = 8.5,
                minClapToLowRatio = 1.15,
                maxHissToClapRatio = 1.05,
                minCrestFactor = 3.0
            )
            else -> SensitivityProfile( // MEDIUM (balanced & consistent)
                minPeak = 6_800.0,
                minClapBandRms = 1_450.0,
                attackJumpRatio = 6.2,
                minClapToLowRatio = 0.90,
                maxHissToClapRatio = 1.25,
                minCrestFactor = 2.7
            )
        }
    }

    /**
     * Opens AudioRecord preferring un-AGC'd audio sources so hardware Automatic Gain Control
     * does not randomly boost tiny ambient clicks into false alarms or squash loud claps.
     */
    @SuppressLint("MissingPermission")
    private fun openBestAudioRecord(bufferBytes: Int): Pair<AudioRecord?, String> {
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                add(MediaRecorder.AudioSource.UNPROCESSED to "UNPROCESSED")
            }
            add(MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION")
            add(MediaRecorder.AudioSource.MIC to "MIC")
        }
        for ((src, label) in candidates) {
            var rec: AudioRecord? = null
            try {
                rec = AudioRecord(
                    src,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    rec.startRecording()
                    if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        return rec to label
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "AudioSource $label failed: ${t.message}")
            }
            try { rec?.stop() } catch (_: Throwable) {}
            try { rec?.release() } catch (_: Throwable) {}
        }
        return null to "NONE"
    }

    /**
     * In-place Radix-2 Cooley-Tukey FFT on arrays of length FFT_SIZE (256).
     */
    private fun fftInPlace(real: DoubleArray, imag: DoubleArray) {
        for (i in 0 until FFT_SIZE) {
            val j = bitReverse[i]
            if (j > i) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }
        var len = 2
        while (len <= FFT_SIZE) {
            val half = len shr 1
            val ang = -2.0 * PI / len
            val wStepR = cos(ang)
            val wStepI = sin(ang)
            var i = 0
            while (i < FFT_SIZE) {
                var wR = 1.0
                var wI = 0.0
                for (j in 0 until half) {
                    val uR = real[i + j]
                    val uI = imag[i + j]
                    val idx = i + j + half
                    val vR = real[idx] * wR - imag[idx] * wI
                    val vI = real[idx] * wI + imag[idx] * wR
                    real[i + j] = uR + vR
                    imag[i + j] = uI + vI
                    real[idx] = uR - vR
                    imag[idx] = uI - vI
                    val nextWR = wR * wStepR - wI * wStepI
                    wI = wR * wStepI + wI * wStepR
                    wR = nextWR
                }
                i += len
            }
            len = len shl 1
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun CoroutineScope.runDetectionLoop(appContext: Context) {
        val minBufBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(READ_BATCH_SAMPLES * 2 * 2)

        val batchBuffer = ShortArray(READ_BATCH_SAMPLES)
        val frameBuffer = ShortArray(HOP_SAMPLES)
        val fftReal = DoubleArray(FFT_SIZE)
        val fftImag = DoubleArray(FFT_SIZE)
        var lastSirenEndedAt = 0L
        var wasSirenPlaying = false

        while (isActive) {
            if (!shouldListen(appContext)) {
                _status.value = _status.value.copy(isListening = false, pendingClapCount = 0)
                break
            }

            var audioRecord: AudioRecord? = null
            try {
                val (opened, sourceLabel) = openBestAudioRecord(minBufBytes * 2)
                audioRecord = opened
                if (audioRecord == null) {
                    _status.value = _status.value.copy(
                        isListening = false,
                        pendingClapCount = 0,
                        lastError = "Mic busy or unavailable — retrying..."
                    )
                    delay(3_000L)
                    continue
                }

                val sessionStartedAt = System.currentTimeMillis()
                Log.i(TAG, "Spectral Clap-to-Ring started (source=$sourceLabel)")
                _status.value = _status.value.copy(
                    isListening = true,
                    hasMicPermission = true,
                    pendingClapCount = 0,
                    lastError = null,
                    lastDebugHint = "Mic ready ($sourceLabel)"
                )

                // Adaptive background baseline in the 1–4.5 kHz clap band
                var clapBandFloor = 180.0
                var quietFramesSinceLastBurst = 0

                // Active candidate burst tracking
                var inBurst = false
                var burstStartMs = 0L
                var burstPreFloor = 180.0
                var burstMaxPeak = 0.0
                var burstMaxClapBand = 0.0
                var burstBestClapToLow = 0.0
                var burstHissAtBest = 0.0
                var burstBestCrest = 0.0
                var burstFrames = 0
                var burstTooLong = false

                // Multi-clap sequence tracking
                var clapCount = 0
                var lastClapAtMs = 0L
                var lastClapPeak = 0.0
                var lastTriggerAtMs = 0L
                var consecutiveReadErrors = 0

                // Pre-burst history: ensure environment wasn't already loud/speaking right before spike
                val recentClapBand = DoubleArray(4) { 180.0 }
                var recentIdx = 0
                var quietFftSkipCounter = 0
                var permCheckCounter = 0

                while (isActive && cachedEligible && cachedEnabled && cachedHasMicPerm) {
                    // Lightweight permission sanity check once every ~8s (125 batched reads), zero SharedPreferences/Gson in hot loop
                    if (++permCheckCounter >= 125) {
                        permCheckCounter = 0
                        cachedHasMicPerm = hasMicrophonePermission(appContext)
                        if (!cachedHasMicPerm) break
                    }

                    val readCount = audioRecord.read(batchBuffer, 0, batchBuffer.size)
                    if (readCount <= 0) {
                        consecutiveReadErrors++
                        if (consecutiveReadErrors >= 15) {
                            throw IllegalStateException("AudioRecord read stalled ($readCount)")
                        }
                        delay(50L)
                        continue
                    }
                    consecutiveReadErrors = 0
                    val fullFrames = readCount / FFT_SIZE
                    if (fullFrames <= 0) continue

                    val batchEndNow = System.currentTimeMillis()
                    for (frameIdx in 0 until fullFrames) {
                        System.arraycopy(batchBuffer, frameIdx * FFT_SIZE, frameBuffer, 0, FFT_SIZE)
                        // Preserve exact 16ms frame timing across the 4-frame batch
                        val now = batchEndNow - ((fullFrames - 1 - frameIdx) * 16L)
                        val sirenNow = SirenHelper.isCurrentlyPlaying()
                        if (sirenNow) {
                            wasSirenPlaying = true
                            inBurst = false
                            clapCount = 0
                            if (_status.value.pendingClapCount != 0) {
                                _status.value = _status.value.copy(pendingClapCount = 0)
                            }
                            continue
                        } else if (wasSirenPlaying) {
                            wasSirenPlaying = false
                            lastSirenEndedAt = now
                            inBurst = false
                            clapCount = 0
                            continue
                        }

                    val prof = profileFor(cachedSensitivity)
                    val requiredClaps = cachedRequiredClaps

                    // Expire pending clap chain if gap exceeded
                    if (clapCount > 0 && (now - lastClapAtMs) > MAX_CLAP_GAP_MS) {
                        clapCount = 0
                        _status.value = _status.value.copy(pendingClapCount = 0)
                    }

                    // Remove DC offset and compute peak + RMS first (ultra-cheap time-domain pre-gate)
                    var mean = 0.0
                    for (i in 0 until FFT_SIZE) {
                        mean += frameBuffer[i].toDouble()
                    }
                    mean /= FFT_SIZE

                    var sumSq = 0.0
                    var peak = 0.0
                    for (i in 0 until FFT_SIZE) {
                        val centered = frameBuffer[i].toDouble() - mean
                        val a = abs(centered)
                        if (a > peak) peak = a
                        sumSq += centered * centered
                    }

                    val inWarmup = (now - sessionStartedAt) < WARMUP_MS
                    val inCooldown = (now - lastSirenEndedAt) < POST_SIREN_QUIET_MS ||
                        (now - lastTriggerAtMs) < TRIGGER_COOLDOWN_MS

                    // Skip 256-pt FFT on quiet ambient frames (~90% CPU reduction during silence),
                    // running a calibration FFT every 12th quiet frame (~5 Hz) to track background noise floor.
                    val needsFft = inBurst || inWarmup || inCooldown ||
                        peak >= (prof.minPeak * 0.45) ||
                        (++quietFftSkipCounter >= 12)
                    if (!needsFft) {
                        quietFramesSinceLastBurst = (quietFramesSinceLastBurst + 1).coerceAtMost(1000)
                        continue
                    }
                    quietFftSkipCounter = 0

                    for (i in 0 until FFT_SIZE) {
                        val centered = frameBuffer[i].toDouble() - mean
                        fftReal[i] = centered * hannWindow[i]
                        fftImag[i] = 0.0
                    }
                    val frameRms = sqrt(sumSq / FFT_SIZE).coerceAtLeast(1.0)
                    val crestFactor = peak / frameRms

                    // Compute 256-point FFT and extract normalized band magnitudes
                    fftInPlace(fftReal, fftImag)

                    var lowPower = 0.0
                    for (b in LOW_BIN_START..LOW_BIN_END) {
                        val r = fftReal[b]; val im = fftImag[b]
                        lowPower += r * r + im * im
                    }
                    var clapPower = 0.0
                    for (b in CLAP_BIN_START..CLAP_BIN_END) {
                        val r = fftReal[b]; val im = fftImag[b]
                        clapPower += r * r + im * im
                    }
                    var hissPower = 0.0
                    for (b in HISS_BIN_START..HISS_BIN_END) {
                        val r = fftReal[b]; val im = fftImag[b]
                        hissPower += r * r + im * im
                    }

                    // Parseval-calibrated time-domain RMS for the 1.0–4.5 kHz hand-clap band (Hann window gain^2 = 0.375)
                    val parsevalFactor = 2.0 / (FFT_SIZE.toDouble() * FFT_SIZE.toDouble() * 0.375)
                    val clapBandRms = sqrt(clapPower * parsevalFactor)

                    // Bandwidth-normalized per-bin spectral density for tonal shape comparison
                    // (flat white noise = 1.0, voice/door/bump = 0.1–0.5, crisp hand clap = 0.9–3.5)
                    val lowDensity = sqrt(lowPower / (LOW_BIN_END - LOW_BIN_START + 1))
                    val clapDensity = sqrt(clapPower / (CLAP_BIN_END - CLAP_BIN_START + 1))
                    val hissDensity = sqrt(hissPower / (HISS_BIN_END - HISS_BIN_START + 1))

                    // Warmup / post-siren / post-trigger cooldown: only calibrate background floor
                    if (inWarmup || inCooldown) {
                        clapBandFloor = (clapBandFloor * 0.85 + clapBandRms * 0.15).coerceIn(45.0, 1_800.0)
                        recentClapBand[recentIdx] = clapBandRms
                        recentIdx = (recentIdx + 1) % recentClapBand.size
                        inBurst = false
                        if (clapCount != 0) {
                            clapCount = 0
                            _status.value = _status.value.copy(pendingClapCount = 0)
                        }
                        continue
                    }

                    // Dynamic threshold based on calm background floor
                    val startThreshold = (clapBandFloor * prof.attackJumpRatio).coerceAtLeast(prof.minClapBandRms)
                    // Hysteresis release at 40% of startThreshold so reverberant tail finishes cleanly
                    val sustainThreshold = startThreshold * 0.40

                    val isSpikeFrame = if (!inBurst) {
                        clapBandRms >= startThreshold && peak >= prof.minPeak
                    } else {
                        clapBandRms >= sustainThreshold
                    }

                    if (isSpikeFrame) {
                        val clapToLow = clapDensity / lowDensity.coerceAtLeast(1.0)
                        val hissToClap = hissDensity / clapDensity.coerceAtLeast(1.0)
                        if (!inBurst) {
                            inBurst = true
                            burstStartMs = now
                            // Pre-clap level = average of last 4 frames (~64 ms)
                            var preSum = 0.0
                            for (v in recentClapBand) preSum += v
                            burstPreFloor = (preSum / recentClapBand.size).coerceAtLeast(45.0)
                            burstMaxPeak = peak
                            burstMaxClapBand = clapBandRms
                            burstBestClapToLow = clapToLow
                            burstHissAtBest = hissToClap
                            burstBestCrest = crestFactor
                            burstFrames = 1
                            burstTooLong = false
                        } else {
                            burstFrames++
                            if (peak > burstMaxPeak) burstMaxPeak = peak
                            if (clapBandRms > burstMaxClapBand) {
                                burstMaxClapBand = clapBandRms
                                burstBestClapToLow = clapToLow
                                burstHissAtBest = hissToClap
                            }
                            if (crestFactor > burstBestCrest) burstBestCrest = crestFactor
                            if ((now - burstStartMs) > MAX_BURST_MS || burstFrames > 7) {
                                burstTooLong = true
                            }
                        }
                    } else {
                        if (inBurst) {
                            val durMs = now - burstStartMs
                            inBurst = false

                            val sharpAttack = (burstMaxClapBand / burstPreFloor) >= (prof.attackJumpRatio * 0.72)
                            val hadQuietValley = (clapCount == 0 && quietFramesSinceLastBurst >= 2) ||
                                (clapCount > 0 && quietFramesSinceLastBurst >= MIN_QUIET_VALLEY_FRAMES)
                            val spectralOk = burstBestClapToLow >= prof.minClapToLowRatio &&
                                burstHissAtBest <= prof.maxHissToClapRatio
                            val crestOk = burstBestCrest >= prof.minCrestFactor
                            val gapOk = (now - lastClapAtMs) >= MIN_CLAP_GAP_MS

                            if (!burstTooLong &&
                                durMs <= MAX_BURST_MS &&
                                hadQuietValley &&
                                sharpAttack &&
                                spectralOk &&
                                crestOk &&
                                gapOk
                            ) {
                                val gap = now - lastClapAtMs
                                val peakRatio = if (lastClapPeak > 0.0) burstMaxPeak / lastClapPeak else 1.0
                                val consistentVolume = (clapCount == 0) || (peakRatio in 0.28..3.5)

                                if (clapCount > 0 && gap in MIN_CLAP_GAP_MS..MAX_CLAP_GAP_MS && consistentVolume) {
                                    clapCount++
                                } else {
                                    clapCount = 1
                                }
                                lastClapAtMs = now
                                lastClapPeak = burstMaxPeak

                                Log.d(
                                    TAG,
                                    "Valid CLAP $clapCount/$requiredClaps (dur=${durMs}ms, peak=${burstMaxPeak.toInt()}, " +
                                        "cBand=${burstMaxClapBand.toInt()}, c/l=${"%.2f".format(burstBestClapToLow)}, " +
                                        "h/c=${"%.2f".format(burstHissAtBest)}, crest=${"%.2f".format(burstBestCrest)})"
                                )

                                if (clapCount >= requiredClaps) {
                                    Log.i(TAG, "CLAP SEQUENCE MATCHED ($requiredClaps claps) -> Triggering Siren!")
                                    clapCount = 0
                                    lastTriggerAtMs = now
                                    _status.value = _status.value.copy(
                                        pendingClapCount = 0,
                                        lastClapAtMs = now,
                                        lastTriggerAtMs = now,
                                        lastDebugHint = "Triggered! ($requiredClaps claps matched)"
                                    )
                                    SirenHelper.ring(appContext, "👏 Clap-to-Find Alarm")
                                } else {
                                    _status.value = _status.value.copy(
                                        pendingClapCount = clapCount,
                                        lastClapAtMs = now,
                                        lastDebugHint = "Clap $clapCount/$requiredClaps heard..."
                                    )
                                }
                            } else {
                                // Sustained sound (voice/TV/music) resets pending chain so speech never bridges claps
                                if (burstTooLong && clapCount > 0) {
                                    clapCount = 0
                                    _status.value = _status.value.copy(pendingClapCount = 0)
                                }
                                val reason = when {
                                    burstTooLong || durMs > MAX_BURST_MS -> "too long (${durMs}ms)"
                                    !spectralOk -> "not clap tone (c/l=${"%.1f".format(burstBestClapToLow)})"
                                    !crestOk -> "not sharp (${"%.1f".format(burstBestCrest)})"
                                    !sharpAttack -> "background too loud"
                                    else -> "echo/gap"
                                }
                                Log.v(TAG, "Ignored non-clap impulse: $reason")
                            }
                            quietFramesSinceLastBurst = 0
                        } else {
                            quietFramesSinceLastBurst = (quietFramesSinceLastBurst + 1).coerceAtMost(1000)
                        }

                        // Update pre-clap ring buffer and adapt background floor smoothly on quiet frames
                        recentClapBand[recentIdx] = clapBandRms
                        recentIdx = (recentIdx + 1) % recentClapBand.size
                        // Track noise upward gently and downward slightly faster so it recovers after speech
                        val alpha = if (clapBandRms < clapBandFloor) 0.06 else 0.025
                        clapBandFloor = (clapBandFloor * (1.0 - alpha) + clapBandRms * alpha).coerceIn(45.0, 1_800.0)
                    }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Clap detector mic loop interrupted: ${t.message}")
                _status.value = _status.value.copy(
                    isListening = false,
                    pendingClapCount = 0,
                    lastError = t.message ?: "Microphone interrupted"
                )
                delay(3_000L)
            } finally {
                try { audioRecord?.stop() } catch (_: Throwable) {}
                try { audioRecord?.release() } catch (_: Throwable) {}
                _status.value = _status.value.copy(isListening = false, pendingClapCount = 0)
            }
        }
    }
}
