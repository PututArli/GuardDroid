package com.guarddroid.app

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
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
 * Blinks the rear camera flashlight in a high-visibility SOS pattern so a lost
 * phone can be spotted quickly in dark places.
 *
 * Uses a generation token + [Mutex] handoff so repeated `FLASH` commands cleanly
 * wait for any previous run's cleanup before starting and can never have their
 * torch turned off by an older coroutine's `finally` block.
 */
object FlashlightController {

    private const val TAG = "FlashlightController"

    private val transitionMutex = Mutex()
    private val generation = AtomicLong(0L)

    @Volatile private var activeJob: Job? = null
    @Volatile private var activeCameraId: String? = null
    @Volatile private var activeManager: CameraManager? = null

    val isFlashing: Boolean
        get() = activeJob?.isActive == true

    suspend fun blinkSos(context: Context, seconds: Int = 20): Boolean = withContext(Dispatchers.IO) {
        val cm = context.getSystemService(CameraManager::class.java) ?: return@withContext false
        val camId = findFlashCameraId(cm) ?: return@withContext false

        val myGen: Long
        transitionMutex.withLock {
            val prev = activeJob
            myGen = generation.incrementAndGet()
            if (prev != null && prev.isActive) {
                runCatching { prev.cancelAndJoin() }
            }
            activeManager = cm
            activeCameraId = camId
            activeJob = currentCoroutineContext()[Job]
        }

        // Brief settle pause after previous torch release so OEM camera HALs don't reject setTorchMode
        var firstOnOk = setTorchWithRetry(cm, camId, true)
        if (!firstOnOk) {
            Log.w(TAG, "Unable to enable camera torch $camId")
            if (generation.get() == myGen) {
                activeJob = null
            }
            return@withContext false
        }

        val endAt = System.currentTimeMillis() + seconds * 1000L
        try {
            var isFirst = true
            while (System.currentTimeMillis() < endAt && generation.get() == myGen) {
                if (!isFirst) {
                    setTorchWithRetry(cm, camId, true)
                }
                isFirst = false
                delay(320L)
                if (generation.get() != myGen) break
                setTorch(cm, camId, false)
                delay(240L)
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Flashlight SOS failed: ${e.message}")
            false
        } finally {
            if (generation.get() == myGen) {
                setTorch(cm, camId, false)
                activeJob = null
            }
        }
    }

    fun stop(): Boolean {
        val wasRunning = isFlashing
        generation.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        val cm = activeManager
        val id = activeCameraId
        if (cm != null && id != null) {
            setTorch(cm, id, false)
        }
        return wasRunning
    }

    private fun findFlashCameraId(cm: CameraManager): String? = runCatching {
        cm.cameraIdList.firstOrNull { id ->
            val chars = cm.getCameraCharacteristics(id)
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val lens = chars.get(CameraCharacteristics.LENS_FACING)
            hasFlash && lens == CameraCharacteristics.LENS_FACING_BACK
        } ?: cm.cameraIdList.firstOrNull { id ->
            cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    }.getOrNull()

    private suspend fun setTorchWithRetry(cm: CameraManager, camId: String, on: Boolean): Boolean {
        if (setTorch(cm, camId, on)) return true
        delay(250L)
        return setTorch(cm, camId, on)
    }

    private fun setTorch(cm: CameraManager, camId: String, on: Boolean): Boolean =
        runCatching {
            cm.setTorchMode(camId, on)
            true
        }.onFailure { e ->
            Log.w(TAG, "setTorchMode($camId, $on) failed: ${e.message}")
        }.getOrDefault(false)
}
