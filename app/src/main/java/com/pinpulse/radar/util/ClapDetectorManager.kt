package com.pinpulse.radar.util

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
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
import kotlin.math.abs
import kotlin.math.sqrt

data class ClapDetectorStatus(
    val isListening: Boolean = false,
    val hasMicPermission: Boolean = false,
    val isEnabled: Boolean = true,
    val sensitivity: String = "MEDIUM",
    val lastClapAtMs: Long = 0L,
    val lastTriggerAtMs: Long = 0L,
    val lastError: String? = null
)

/**
 * Always-on low-CPU double-clap detector exclusively for ayoubadala9@gmail.com.
 * Uses adaptive noise floor + impulse attack/decay + zero-crossing rate checks
 * to trigger SirenHelper.ring() on 2 sharp claps within ~1.25s while rejecting speech/TV.
 */
object ClapDetectorManager {
    private const val TAG = "ClapDetectorManager"
    private const val SAMPLE_RATE = 16_000
    private const val FRAME_SAMPLES = 320 // 20 ms per frame at 16 kHz

    // Double-clap timing windows
    private const val MIN_CLAP_GAP_MS = 180L
    private const val MAX_DOUBLE_CLAP_WINDOW_MS = 1_300L
    private const val TRIGGER_COOLDOWN_MS = 4_000L
    private const val POST_SIREN_QUIET_MS = 2_500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()

    @Volatile
    private var listenerJob: Job? = null

    private val _status = MutableStateFlow(ClapDetectorStatus())
    val status: StateFlow<ClapDetectorStatus> = _status.asStateFlow()

    fun hasMicrophonePermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun shouldListen(context: Context): Boolean {
        val prefs = AppPreferences(context.applicationContext)
        val user = prefs.loadCurrentUser() ?: return false
        if (!AppPreferences.isClapToRingEligible(user.email)) return false
        if (!prefs.isClapToRingEnabled()) return false
        return hasMicrophonePermission(context.applicationContext)
    }

    fun refresh(context: Context) {
        val appCtx = context.applicationContext
        val prefs = AppPreferences(appCtx)
        val user = prefs.loadCurrentUser()
        val eligible = AppPreferences.isClapToRingEligible(user?.email)
        val enabled = prefs.isClapToRingEnabled()
        val hasPerm = hasMicrophonePermission(appCtx)
        val sensitivity = prefs.getClapSensitivity()

        if (!eligible || !enabled) {
            stop()
            _status.value = _status.value.copy(
                isListening = false,
                hasMicPermission = hasPerm,
                isEnabled = enabled,
                sensitivity = sensitivity,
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
                lastError = "Microphone permission required"
            )
            return
        }

        _status.value = _status.value.copy(
            hasMicPermission = true,
            isEnabled = true,
            sensitivity = sensitivity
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
        _status.value = _status.value.copy(isListening = false)
    }

    private data class SensitivityProfile(
        val minPeak: Double,
        val minRms: Double,
        val spikeMultiplier: Double,
        val minZcr: Double
    )

    private fun profileFor(level: String): SensitivityProfile {
        return when (level.uppercase()) {
            "HIGH" -> SensitivityProfile(
                minPeak = 6_500.0,
                minRms = 1_500.0,
                spikeMultiplier = 3.2,
                minZcr = 0.05
            )
            "LOW" -> SensitivityProfile(
                minPeak = 13_500.0,
                minRms = 3_400.0,
                spikeMultiplier = 5.0,
                minZcr = 0.08
            )
            else -> SensitivityProfile( // MEDIUM (default)
                minPeak = 9_500.0,
                minRms = 2_300.0,
                spikeMultiplier = 4.0,
                minZcr = 0.06
            )
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun CoroutineScope.runDetectionLoop(appContext: Context) {
        val prefs = AppPreferences(appContext)
        val minBufBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(FRAME_SAMPLES * 2 * 4)

        val frameBuffer = ShortArray(FRAME_SAMPLES)
        var lastSirenEndedAt = 0L
        var wasSirenPlaying = false

        while (isActive) {
            if (!shouldListen(appContext)) {
                _status.value = _status.value.copy(isListening = false)
                break
            }

            var audioRecord: AudioRecord? = null
            try {
                audioRecord = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBufBytes * 2
                )

                if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                    _status.value = _status.value.copy(
                        isListening = false,
                        lastError = "Microphone busy or unavailable"
                    )
                    try {
                        audioRecord.release()
                    } catch (_: Throwable) {}
                    delay(3_000L)
                    continue
                }

                audioRecord.startRecording()
                if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    _status.value = _status.value.copy(
                        isListening = false,
                        lastError = "Mic in use by another app"
                    )
                    try {
                        audioRecord.release()
                    } catch (_: Throwable) {}
                    delay(3_000L)
                    continue
                }

                Log.i(TAG, "Clap-to-Ring microphone listener started")
                _status.value = _status.value.copy(
                    isListening = true,
                    hasMicPermission = true,
                    lastError = null
                )

                var noiseFloorRms = 350.0
                var inSpike = false
                var spikeStartMs = 0L
                var spikeMaxPeak = 0.0
                var spikeMaxRms = 0.0
                var spikeMaxZcr = 0.0
                var spikeFrames = 0
                var firstClapAtMs = 0L
                var lastAcceptedClapAtMs = 0L
                var lastTriggerAtMs = 0L
                var consecutiveReadErrors = 0

                while (isActive && shouldListen(appContext)) {
                    val readCount = audioRecord.read(frameBuffer, 0, frameBuffer.size)
                    if (readCount <= 0) {
                        consecutiveReadErrors++
                        if (consecutiveReadErrors >= 15) {
                            throw IllegalStateException("AudioRecord read stalled ($readCount)")
                        }
                        delay(50L)
                        continue
                    }
                    consecutiveReadErrors = 0

                    val now = System.currentTimeMillis()
                    val sirenNow = SirenHelper.isCurrentlyPlaying()
                    if (sirenNow) {
                        wasSirenPlaying = true
                        inSpike = false
                        firstClapAtMs = 0L
                        continue
                    } else if (wasSirenPlaying) {
                        wasSirenPlaying = false
                        lastSirenEndedAt = now
                        inSpike = false
                        firstClapAtMs = 0L
                        continue
                    }

                    if (now - lastSirenEndedAt < POST_SIREN_QUIET_MS || now - lastTriggerAtMs < TRIGGER_COOLDOWN_MS) {
                        inSpike = false
                        firstClapAtMs = 0L
                        continue
                    }

                    // Compute frame peak, RMS, and zero-crossing rate
                    var sumSq = 0.0
                    var peak = 0
                    var zeroCrossings = 0
                    var prev = frameBuffer[0].toInt()
                    for (i in 0 until readCount) {
                        val s = frameBuffer[i].toInt()
                        val a = abs(s)
                        if (a > peak) peak = a
                        sumSq += s.toDouble() * s.toDouble()
                        if (i > 0 && ((s >= 0 && prev < 0) || (s < 0 && prev >= 0))) {
                            zeroCrossings++
                        }
                        prev = s
                    }
                    val rms = sqrt(sumSq / readCount)
                    val zcr = zeroCrossings.toDouble() / readCount.toDouble()

                    val sensitivityLevel = prefs.getClapSensitivity()
                    val prof = profileFor(sensitivityLevel)
                    val spikeThresholdRms = (noiseFloorRms * prof.spikeMultiplier).coerceAtLeast(prof.minRms)

                    // Expire first clap if double-clap window elapsed
                    if (firstClapAtMs > 0L && (now - firstClapAtMs) > MAX_DOUBLE_CLAP_WINDOW_MS) {
                        firstClapAtMs = 0L
                    }

                    val isHighEnergy = rms >= spikeThresholdRms && peak >= prof.minPeak

                    if (isHighEnergy) {
                        if (!inSpike) {
                            inSpike = true
                            spikeStartMs = now
                            spikeMaxPeak = peak.toDouble()
                            spikeMaxRms = rms
                            spikeMaxZcr = zcr
                            spikeFrames = 1
                        } else {
                            spikeFrames++
                            if (peak > spikeMaxPeak) spikeMaxPeak = peak.toDouble()
                            if (rms > spikeMaxRms) spikeMaxRms = rms
                            if (zcr > spikeMaxZcr) spikeMaxZcr = zcr
                        }
                    } else {
                        if (inSpike) {
                            val spikeDurationMs = now - spikeStartMs
                            inSpike = false

                            // A real hand clap is a short sharp impulse (<= 160 ms, <= 8 frames) with broadband ZCR
                            val isSharpClap = spikeDurationMs <= 160L &&
                                spikeFrames <= 8 &&
                                spikeMaxPeak >= prof.minPeak &&
                                spikeMaxRms >= prof.minRms &&
                                spikeMaxZcr >= prof.minZcr &&
                                (now - lastAcceptedClapAtMs) >= MIN_CLAP_GAP_MS

                            if (isSharpClap) {
                                lastAcceptedClapAtMs = now
                                _status.value = _status.value.copy(lastClapAtMs = now)
                                Log.d(TAG, "Clap impulse detected (dur=${spikeDurationMs}ms, peak=${spikeMaxPeak.toInt()}, rms=${spikeMaxRms.toInt()}, zcr=${"%.2f".format(spikeMaxZcr)})")

                                if (firstClapAtMs == 0L) {
                                    firstClapAtMs = now
                                } else {
                                    val gap = now - firstClapAtMs
                                    if (gap in MIN_CLAP_GAP_MS..MAX_DOUBLE_CLAP_WINDOW_MS) {
                                        Log.i(TAG, "DOUBLE CLAP DETECTED (gap=${gap}ms) -> Triggering Siren!")
                                        firstClapAtMs = 0L
                                        lastTriggerAtMs = now
                                        _status.value = _status.value.copy(lastTriggerAtMs = now)
                                        SirenHelper.ring(appContext, "👏 Clap-to-Find Alarm")
                                    } else {
                                        firstClapAtMs = now
                                    }
                                }
                            }
                        }

                        // Slowly adapt noise floor on non-spike frames
                        noiseFloorRms = (noiseFloorRms * 0.96 + rms * 0.04).coerceIn(180.0, 2_500.0)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Clap detector mic loop interrupted: ${t.message}")
                _status.value = _status.value.copy(
                    isListening = false,
                    lastError = t.message ?: "Microphone interrupted"
                )
                delay(3_000L)
            } finally {
                try {
                    audioRecord?.stop()
                } catch (_: Throwable) {}
                try {
                    audioRecord?.release()
                } catch (_: Throwable) {}
                _status.value = _status.value.copy(isListening = false)
            }
        }
    }
}
