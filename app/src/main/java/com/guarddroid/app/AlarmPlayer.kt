package com.guarddroid.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * Sounds a loud alarm to physically locate the phone, even when on silent.
 *
 * Uses a generation token + [Mutex] so repeated `RING` commands wait cleanly for
 * any prior run to release audio/vibration and preserve the user's true original
 * alarm volume.
 */
object AlarmPlayer {

    private const val TAG = "AlarmPlayer"

    private val transitionMutex = Mutex()
    private val generation = AtomicLong(0L)

    @Volatile private var ringtone: Ringtone? = null
    @Volatile private var activeJob: Job? = null
    @Volatile private var activeVibrator: Vibrator? = null
    @Volatile private var activeAudioManager: AudioManager? = null
    @Volatile private var savedOriginalVolume: Int? = null

    val isRinging: Boolean
        get() = activeJob?.isActive == true

    /** Plays the alarm on the ALARM stream at max volume for [seconds]. */
    suspend fun ring(context: Context, seconds: Int = 30) = withContext(Dispatchers.Main) {
        val am = context.getSystemService(AudioManager::class.java)
        val myGen: Long

        transitionMutex.withLock {
            val prev = activeJob
            myGen = generation.incrementAndGet()
            if (prev != null && prev.isActive) {
                runCatching { prev.cancelAndJoin() }
            }
            stopMediaOnly()
            if (am != null) {
                activeAudioManager = am
                if (savedOriginalVolume == null) {
                    savedOriginalVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
                }
            }
            activeJob = currentCoroutineContext()[Job]
        }

        if (am != null) {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, max, 0) }
        }

        try {
            val uri = RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            if (generation.get() == myGen) {
                ringtone = RingtoneManager.getRingtone(context, uri)?.also {
                    it.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.isLooping = true
                    it.play()
                }
                startVibration(context)
            }
            delay(seconds * 1000L)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Alarm failed: ${e.message}")
        } finally {
            if (generation.get() == myGen) {
                stopMediaOnly()
                activeJob = null
                val orig = savedOriginalVolume
                savedOriginalVolume = null
                if (am != null && orig != null) {
                    runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, orig, 0) }
                }
            }
        }
    }

    /** Immediately stops sound, cancels vibration, and aborts any active alarm coroutine. */
    fun stop(): Boolean {
        val wasRunning = isRinging || ringtone != null
        generation.incrementAndGet()
        stopMediaOnly()
        activeJob?.cancel()
        activeJob = null
        val orig = savedOriginalVolume
        savedOriginalVolume = null
        val am = activeAudioManager
        if (am != null && orig != null) {
            runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, orig, 0) }
        }
        return wasRunning
    }

    private fun stopMediaOnly() {
        runCatching { ringtone?.stop() }
        ringtone = null
        runCatching { activeVibrator?.cancel() }
        activeVibrator = null
    }

    private fun startVibration(context: Context) {
        val v = getVibrator(context) ?: return
        if (!v.hasVibrator()) return
        activeVibrator = v
        val pattern = longArrayOf(0, 700, 300)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            v.vibrate(VibrationEffect.createWaveform(pattern, 0))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(pattern, 0)
        }
    }

    private fun getVibrator(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }
}
