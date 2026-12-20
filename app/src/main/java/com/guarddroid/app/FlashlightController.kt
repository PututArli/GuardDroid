package com.guarddroid.app

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Blinks the rear camera flashlight in a high-visibility SOS pattern so a lost
 * phone can be spotted quickly in dark places. Stops cleanly on [stop].
 */
object FlashlightController {

    private const val TAG = "FlashlightController"

    @Volatile private var activeJob: Job? = null
    @Volatile private var activeCameraId: String? = null
    @Volatile private var activeManager: CameraManager? = null

    val isFlashing: Boolean
        get() = activeJob?.isActive == true

    suspend fun blinkSos(context: Context, seconds: Int = 20): Boolean = withContext(Dispatchers.IO) {
        stop()
        val cm = context.getSystemService(CameraManager::class.java) ?: return@withContext false
        val camId = findFlashCameraId(cm) ?: return@withContext false
        activeManager = cm
        activeCameraId = camId
        activeJob = currentCoroutineContext()[Job]

        val endAt = System.currentTimeMillis() + seconds * 1000L
        try {
            while (System.currentTimeMillis() < endAt) {
                setTorch(cm, camId, true)
                delay(280L)
                setTorch(cm, camId, false)
                delay(220L)
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Flashlight SOS failed: ${e.message}")
            false
        } finally {
            setTorch(cm, camId, false)
            activeJob = null
        }
    }

    fun stop(): Boolean {
        val wasRunning = isFlashing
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

    private fun setTorch(cm: CameraManager, camId: String, on: Boolean) {
        runCatching { cm.setTorchMode(camId, on) }
    }
}
