package com.amngaze

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Module 2 Foreground Service (`foregroundServiceType="mediaProjection"`) powering
 * HaramBlur-style Real-Time Regional Blurring (`VirtualDisplay` + `ImageReader` at `480p`,
 * throttled to `6–10 fps` max, synchronized with [HaramBlurRuntimeBus] and [AntiFlickerRegionTracker]).
 */
class HaramBlurProjectionService : Service() {

    companion object {
        private const val TAG = "HaramBlurService"
        private const val NOTIFICATION_ID = 4202
        private const val CHANNEL_ID = "amngaze_haramblur_channel"

        const val ACTION_START_PROJECTION = "com.amngaze.action.START_HARAMBLUR"
        const val ACTION_STOP_PROJECTION = "com.amngaze.action.STOP_HARAMBLUR"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        private const val CAPTURE_WIDTH = 360
        private const val CAPTURE_HEIGHT = 640
        private const val MIN_FRAME_INTERVAL_MS = 85L // ~12 FPS responsive real-time cadence
        private const val SCROLL_FRAME_INTERVAL_MS = 50L

        fun startProjection(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, HaramBlurProjectionService::class.java).apply {
                action = ACTION_START_PROJECTION
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopProjection(context: Context) {
            val intent = Intent(context, HaramBlurProjectionService::class.java).apply {
                action = ACTION_STOP_PROJECTION
            }
            context.startService(intent)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private lateinit var moderationEngine: ContentModerationEngine
    private lateinit var regionalWindowManager: RegionalBlurWindowManager
    private val regionTracker = AntiFlickerRegionTracker()

    private val isFrameProcessing = AtomicBoolean(false)
    private var lastFrameProcessedTimeMs: Long = 0L
    private var lastFullAiScanTimeMs: Long = 0L
    private var previousExteriorSig: FloatArray? = null
    private var lastCleanFrameBitmap: Bitmap? = null
    private val patchRestoreCanvas = android.graphics.Canvas()
    private val patchRect = android.graphics.Rect()

    private val pendingFrameLock = Any()
    private var pendingLatestBitmap: Bitmap? = null
    private val hasPendingSettledFrame = AtomicBoolean(false)

    private val drainPendingRunnable = Runnable {
        if (!hasPendingSettledFrame.compareAndSet(true, false)) return@Runnable
        var bitmapToProcess: Bitmap? = null
        synchronized(pendingFrameLock) {
            val pending = pendingLatestBitmap
            if (pending != null && !pending.isRecycled) {
                bitmapToProcess = pending.copy(Bitmap.Config.ARGB_8888, false)
            }
        }
        if (bitmapToProcess != null) {
            if (isFrameProcessing.compareAndSet(false, true)) {
                lastFrameProcessedTimeMs = SystemClock.elapsedRealtime()
                val scrollOccurred = HaramBlurRuntimeBus.consumeScrollFlag()
                processFrameBitmap(bitmapToProcess!!, scrollOccurred)
            } else {
                hasPendingSettledFrame.set(true)
                bitmapToProcess?.recycle()
            }
        }
    }

    private val stationaryVerificationRunnable = Runnable {
        var bitmapToProcess: Bitmap? = null
        synchronized(pendingFrameLock) {
            val pending = pendingLatestBitmap
            if (pending != null && !pending.isRecycled) {
                bitmapToProcess = pending.copy(Bitmap.Config.ARGB_8888, false)
            }
        }
        if (bitmapToProcess != null) {
            if (isFrameProcessing.compareAndSet(false, true)) {
                lastFrameProcessedTimeMs = SystemClock.elapsedRealtime()
                val scrollOccurred = HaramBlurRuntimeBus.consumeScrollFlag()
                processFrameBitmap(bitmapToProcess!!, scrollOccurred)
            } else {
                hasPendingSettledFrame.set(true)
                bitmapToProcess?.recycle()
            }
        }
    }

    private fun checkAndDrainPendingSettledFrame() {
        if (hasPendingSettledFrame.get()) {
            workerHandler?.removeCallbacks(drainPendingRunnable)
            workerHandler?.postDelayed(drainPendingRunnable, 35L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        moderationEngine = ContentModerationEngine(this)
        regionalWindowManager = RegionalBlurWindowManager(this)
        workerThread = HandlerThread("HaramBlurFrameWorker").apply { start() }
        workerHandler = Handler(workerThread!!.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_PROJECTION -> {
                stopSelfCleanly()
                return START_NOT_STICKY
            }
            ACTION_START_PROJECTION -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (resultCode == Activity.RESULT_OK && resultData != null) {
                    startForegroundWithProjectionType()
                    initializeMediaProjection(resultCode, resultData)
                } else {
                    stopSelfCleanly()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundWithProjectionType() {
        createNotificationChannel()
        val notification = buildForegroundNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun initializeMediaProjection(resultCode: Int, resultData: Intent) {
        releaseProjectionResources()
        try {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mgr.getMediaProjection(resultCode, resultData) ?: run {
                stopSelfCleanly()
                return
            }
            projection.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        mainHandler.post { stopSelfCleanly() }
                    }
                },
                mainHandler
            )

            val densityDpi = resources.displayMetrics.densityDpi
            val reader = ImageReader.newInstance(
                CAPTURE_WIDTH,
                CAPTURE_HEIGHT,
                PixelFormat.RGBA_8888,
                2
            )
            reader.setOnImageAvailableListener(
                { imgReader -> processLatestFrame(imgReader) },
                workerHandler
            )

            val vDisplay = projection.createVirtualDisplay(
                "AmnGazeHaramBlurDisplay",
                CAPTURE_WIDTH,
                CAPTURE_HEIGHT,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                workerHandler
            )

            mediaProjection = projection
            imageReader = reader
            virtualDisplay = vDisplay
            regionalWindowManager.attachIfPermitted()
            HaramBlurRuntimeBus.setProjectionRunning(true)

            HaramBlurRuntimeBus.onEventOccurred = {
                workerHandler?.post {
                    workerHandler?.removeCallbacks(stationaryVerificationRunnable)
                    workerHandler?.postDelayed(stationaryVerificationRunnable, 250L)
                }
            }

            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(PREFS_KEY_HARAMBLUR_ENABLED, true)
                .apply()

            Log.i(TAG, "HaramBlur real-time MediaProjection pipeline started at ${CAPTURE_WIDTH}x${CAPTURE_HEIGHT}.")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start HaramBlur MediaProjection", t)
            stopSelfCleanly()
        }
    }

    private fun copyImageToPendingLocked(image: android.media.Image) {
        synchronized(pendingFrameLock) {
            try {
                val plane = image.planes.firstOrNull() ?: return
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * CAPTURE_WIDTH
                val paddedWidth = CAPTURE_WIDTH + (rowPadding / pixelStride).coerceAtLeast(0)

                if (pendingLatestBitmap == null ||
                    pendingLatestBitmap?.width != CAPTURE_WIDTH ||
                    pendingLatestBitmap?.height != CAPTURE_HEIGHT ||
                    pendingLatestBitmap?.isRecycled == true
                ) {
                    pendingLatestBitmap?.recycle()
                    pendingLatestBitmap = Bitmap.createBitmap(CAPTURE_WIDTH, CAPTURE_HEIGHT, Bitmap.Config.ARGB_8888)
                }

                buffer.rewind()
                val requiredBytes = paddedWidth * CAPTURE_HEIGHT * 4
                val safeBuffer = if (buffer.remaining() < requiredBytes) {
                    val direct = java.nio.ByteBuffer.allocateDirect(requiredBytes)
                    direct.put(buffer)
                    direct.rewind()
                    direct
                } else {
                    buffer
                }

                if (paddedWidth == CAPTURE_WIDTH) {
                    pendingLatestBitmap?.copyPixelsFromBuffer(safeBuffer)
                } else {
                    val tempRaw = Bitmap.createBitmap(paddedWidth, CAPTURE_HEIGHT, Bitmap.Config.ARGB_8888)
                    tempRaw.copyPixelsFromBuffer(safeBuffer)
                    val canvas = android.graphics.Canvas(pendingLatestBitmap!!)
                    canvas.drawBitmap(tempRaw, 0f, 0f, null)
                    tempRaw.recycle()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to copy image to pending buffer", t)
            }
        }
    }

    private fun extractBitmapFromImage(image: android.media.Image): Bitmap? {
        return try {
            val plane = image.planes.firstOrNull() ?: return null
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * CAPTURE_WIDTH
            val paddedWidth = CAPTURE_WIDTH + (rowPadding / pixelStride).coerceAtLeast(0)

            val rawBitmap = Bitmap.createBitmap(paddedWidth, CAPTURE_HEIGHT, Bitmap.Config.ARGB_8888)
            buffer.rewind()
            val requiredBytes = paddedWidth * CAPTURE_HEIGHT * 4
            val safeBuffer = if (buffer.remaining() < requiredBytes) {
                val direct = java.nio.ByteBuffer.allocateDirect(requiredBytes)
                direct.put(buffer)
                direct.rewind()
                direct
            } else {
                buffer
            }
            rawBitmap.copyPixelsFromBuffer(safeBuffer)
            if (paddedWidth != CAPTURE_WIDTH) {
                val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, CAPTURE_WIDTH, CAPTURE_HEIGHT)
                rawBitmap.recycle()
                cropped
            } else {
                rawBitmap
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to extract bitmap from image", t)
            null
        }
    }

    private fun processLatestFrame(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Throwable) {
            null
        } ?: return

        val now = SystemClock.elapsedRealtime()
        val scrollOccurred = HaramBlurRuntimeBus.consumeScrollFlag()
        val minInterval = if (scrollOccurred) SCROLL_FRAME_INTERVAL_MS else MIN_FRAME_INTERVAL_MS
        val isBusy = isFrameProcessing.get()
        val isRateLimited = (now - lastFrameProcessedTimeMs) < minInterval

        if (isBusy || isRateLimited) {
            copyImageToPendingLocked(image)
            hasPendingSettledFrame.set(true)
            image.close()
            return
        }

        if (!isFrameProcessing.compareAndSet(false, true)) {
            copyImageToPendingLocked(image)
            hasPendingSettledFrame.set(true)
            image.close()
            return
        }

        lastFrameProcessedTimeMs = now

        val frameBitmap = try {
            extractBitmapFromImage(image)
        } finally {
            try {
                image.close()
            } catch (_: Throwable) {
            }
        }

        if (frameBitmap == null) {
            isFrameProcessing.set(false)
            checkAndDrainPendingSettledFrame()
            return
        }

        synchronized(pendingFrameLock) {
            try {
                if (pendingLatestBitmap == null ||
                    pendingLatestBitmap?.width != CAPTURE_WIDTH ||
                    pendingLatestBitmap?.height != CAPTURE_HEIGHT ||
                    pendingLatestBitmap?.isRecycled == true
                ) {
                    pendingLatestBitmap?.recycle()
                    pendingLatestBitmap = Bitmap.createBitmap(CAPTURE_WIDTH, CAPTURE_HEIGHT, Bitmap.Config.ARGB_8888)
                }
                val canvas = android.graphics.Canvas(pendingLatestBitmap!!)
                canvas.drawBitmap(frameBitmap, 0f, 0f, null)
            } catch (_: Throwable) {
            }
        }

        processFrameBitmap(frameBitmap, scrollOccurred)
    }

    private fun processFrameBitmap(frameBitmap: Bitmap, scrollOccurred: Boolean) {
        try {
            val now = SystemClock.elapsedRealtime()
            if (scrollOccurred) {
                workerHandler?.removeCallbacks(stationaryVerificationRunnable)
                workerHandler?.postDelayed(stationaryVerificationRunnable, 250L)
            }

            val fgPkg = HaramBlurRuntimeBus.activeForegroundPackage.value
            val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val scope = HaramBlurProtectionScope.entries.getOrElse(
                prefs.getInt(PREFS_KEY_HARAMBLUR_SCOPE, HaramBlurProtectionScope.SYSTEM_WIDE.ordinal)
            ) { HaramBlurProtectionScope.SYSTEM_WIDE }

            // Check if foreground package is exempt (Home Launcher, SystemUI, Settings, AmnGaze)
            val isExemptLauncherOrSelf = fgPkg.isNotEmpty() &&
                FastPathUrlAndKeywordScanner.isProtectedLauncherOrSystemPackage(
                    pkg = fgPkg,
                    selfPackageName = packageName
                )
            if (isExemptLauncherOrSelf) {
                regionTracker.clearAll()
                previousExteriorSig = null
                mainHandler.post {
                    HaramBlurRuntimeBus.updateActiveRegions(emptyList())
                    regionalWindowManager.hideAll()
                }
                return
            }

            // If Mode B (Selected Apps Only) is active, pause when outside selected auto-run apps
            if (scope == HaramBlurProtectionScope.SELECTED_APPS_ONLY && fgPkg.isNotEmpty()) {
                val rawAutoRun = prefs.getString(PREFS_KEY_HARAMBLUR_AUTO_RUN_PACKAGES, "") ?: ""
                val autoRunSet = rawAutoRun.split(";").filter { it.isNotBlank() }.toSet()
                if (autoRunSet.isNotEmpty() && fgPkg !in autoRunSet) {
                    regionTracker.clearAll()
                    previousExteriorSig = null
                    mainHandler.post {
                        HaramBlurRuntimeBus.updateActiveRegions(emptyList())
                        regionalWindowManager.hideAll()
                    }
                    return
                }
            }

            val targetGender = HaramBlurTargetGender.entries.getOrElse(
                prefs.getInt(PREFS_KEY_HARAMBLUR_TARGET_GENDER, HaramBlurTargetGender.FEMALE.ordinal)
            ) { HaramBlurTargetGender.FEMALE }
            val sensitivity = HaramBlurSensitivity.entries.getOrElse(
                prefs.getInt(PREFS_KEY_HARAMBLUR_SENSITIVITY, HaramBlurSensitivity.MEDIUM.ordinal)
            ) { HaramBlurSensitivity.MEDIUM }
            val overlayStyle = HaramBlurOverlayStyle.entries.getOrElse(
                prefs.getInt(PREFS_KEY_HARAMBLUR_OVERLAY_STYLE, HaramBlurOverlayStyle.BLUR.ordinal)
            ) { HaramBlurOverlayStyle.BLUR }
            val effectStrength = prefs.getInt(PREFS_KEY_HARAMBLUR_EFFECT_STRENGTH, 10).coerceIn(1, 10)

            val scrollDeltaY = HaramBlurRuntimeBus.lastScrollDeltaY
            if (scrollOccurred && kotlin.math.abs(scrollDeltaY) > 0.005f) {
                regionTracker.onScrollDetected(scrollDeltaY)
            }

            val activeTrackedRegions = regionTracker.getActiveRegions()
            val currentLockedRects = activeTrackedRegions.map { it.rectF }
            val currentExteriorSig = regionTracker.computeExteriorLumaSignature(frameBitmap, currentLockedRects)
            val exteriorDiff = regionTracker.computeExteriorLumaDiff(previousExteriorSig, currentExteriorSig)
            previousExteriorSig = currentExteriorSig

            // Per-Region Independent Anti-Flicker & Clean Unoccluded Patch Restoration:
            // For each active TrackedBlurRegion, inspect its 4-pixel exterior border perimeter.
            // If its local perimeter diff < 0.065f or exteriorDiff < 0.055f and no scroll occurred,
            // lock that specific region and composite-restore its unoccluded patch from lastCleanFrameBitmap.
            val lockedRegionIds = HashSet<Int>()
            val cleanRef = lastCleanFrameBitmap
            if (cleanRef != null && !cleanRef.isRecycled && activeTrackedRegions.isNotEmpty() && !scrollOccurred) {
                patchRestoreCanvas.setBitmap(frameBitmap)
                val bw = frameBitmap.width
                val bh = frameBitmap.height
                for (region in activeTrackedRegions) {
                    val localPerimeterDiff = regionTracker.computeRegionPerimeterDiff(
                        prevBitmap = cleanRef,
                        currBitmap = frameBitmap,
                        normRect = region.rectF,
                        borderPx = 4
                    )
                    if (localPerimeterDiff < HaramBlurFilterLogic.PERIMETER_STATIONARY_DIFF_THRESHOLD ||
                        exteriorDiff < HaramBlurFilterLogic.EXTERIOR_STATIONARY_DIFF_THRESHOLD
                    ) {
                        lockedRegionIds.add(region.id)
                    }
                    if (localPerimeterDiff < 0.14f || exteriorDiff < 0.14f) {
                        patchRect.set(
                            (region.rectF.left * bw).toInt().coerceIn(0, bw - 1),
                            (region.rectF.top * bh).toInt().coerceIn(0, bh - 1),
                            (region.rectF.right * bw).toInt().coerceIn(1, bw),
                            (region.rectF.bottom * bh).toInt().coerceIn(1, bh)
                        )
                        if (patchRect.width() > 4 && patchRect.height() > 4) {
                            patchRestoreCanvas.drawBitmap(cleanRef, patchRect, patchRect, null)
                        }
                    }
                }
            }

            // Cache current clean/restored frame for next cycle's unoccluded patch restoration.
            // Never copy pixels inside currentLockedRects so drawn overlay boxes are never burned into the clean reference frame.
            if (lastCleanFrameBitmap == null || lastCleanFrameBitmap?.isRecycled == true) {
                lastCleanFrameBitmap = frameBitmap.copy(Bitmap.Config.ARGB_8888, true)
            } else {
                val bw = frameBitmap.width.toFloat()
                val bh = frameBitmap.height.toFloat()
                patchRestoreCanvas.setBitmap(lastCleanFrameBitmap!!)
                val saveCount = patchRestoreCanvas.save()
                for (normRect in currentLockedRects) {
                    val l = (normRect.left * bw).coerceIn(0f, bw)
                    val t = (normRect.top * bh).coerceIn(0f, bh)
                    val r = (normRect.right * bw).coerceIn(l, bw)
                    val b = (normRect.bottom * bh).coerceIn(t, bh)
                    if (r > l && b > t) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            patchRestoreCanvas.clipOutRect(l, t, r, b)
                        } else {
                            @Suppress("DEPRECATION")
                            patchRestoreCanvas.clipRect(l, t, r, b, android.graphics.Region.Op.DIFFERENCE)
                        }
                    }
                }
                patchRestoreCanvas.drawBitmap(frameBitmap, 0f, 0f, null)
                patchRestoreCanvas.restoreToCount(saveCount)
            }

            // Continue scanning for newly playing video frames or grid cells unless the entire
            // exterior screen is 100% static (< 0.008f) AND we ran a full AI scan within the last 400ms
            val shouldSkipInference = currentLockedRects.isNotEmpty() &&
                !scrollOccurred &&
                exteriorDiff < 0.008f &&
                (now - lastFullAiScanTimeMs) < 400L

            val candidates = if (shouldSkipInference) {
                emptyList()
            } else {
                lastFullAiScanTimeMs = now
                moderationEngine.detectRegionalBlurCandidates(frameBitmap)
            }

            val updatedRegions = regionTracker.updateRegions(
                candidates = candidates,
                exteriorDiff = exteriorDiff,
                scrollOccurred = scrollOccurred,
                nowMs = now,
                targetGender = targetGender,
                sensitivity = sensitivity,
                lockedRegionIds = lockedRegionIds
            )

            // Attach downscaled 12x12 previewPatch from clean reference frame for PIXELATE / BLUR styles.
            // Fast 2-pass box blur on 12x12 patch for BLUR style, forcing every pixel alpha to 0xFF.
            val regionsWithPatches = if (updatedRegions.isNotEmpty() &&
                (overlayStyle == HaramBlurOverlayStyle.BLUR || overlayStyle == HaramBlurOverlayStyle.PIXELATE)
            ) {
                val bw = frameBitmap.width
                val bh = frameBitmap.height
                val cleanRef = lastCleanFrameBitmap
                val cleanSource = if (cleanRef != null && !cleanRef.isRecycled) cleanRef else frameBitmap
                updatedRegions.map { reg ->
                    val existingPatch = reg.previewPatch
                    if (existingPatch != null && !existingPatch.isRecycled && reg.id in lockedRegionIds) {
                        reg
                    } else {
                        val cropL = (reg.rectF.left * bw).toInt().coerceIn(0, bw - 2)
                        val cropT = (reg.rectF.top * bh).toInt().coerceIn(0, bh - 2)
                        val cropR = (reg.rectF.right * bw).toInt().coerceIn(cropL + 2, bw)
                        val cropB = (reg.rectF.bottom * bh).toInt().coerceIn(cropT + 2, bh)
                        val w = cropR - cropL
                        val h = cropB - cropT
                        val patch = try {
                            if (w > 4 && h > 4) {
                                val sub = Bitmap.createBitmap(cleanSource, cropL, cropT, w, h)
                                val scaled = Bitmap.createScaledBitmap(sub, 12, 12, true)
                                if (sub !== cleanSource && !sub.isRecycled) {
                                    sub.recycle()
                                }
                                val finalPatch = if (overlayStyle == HaramBlurOverlayStyle.BLUR) {
                                    val blurred = HaramBlurFilterLogic.fastBoxBlur(scaled, radius = 2)
                                    if (scaled !== blurred && !scaled.isRecycled) {
                                        scaled.recycle()
                                    }
                                    blurred
                                } else {
                                    HaramBlurFilterLogic.forceOpaqueAlpha(scaled)
                                    scaled
                                }
                                finalPatch
                            } else null
                        } catch (_: Throwable) {
                            null
                        }
                        reg.copy(previewPatch = patch)
                    }
                }
            } else {
                updatedRegions
            }

            regionTracker.replaceActiveRegions(regionsWithPatches)

            mainHandler.post {
                HaramBlurRuntimeBus.updateActiveRegions(regionsWithPatches)
                regionalWindowManager.renderRegions(regionsWithPatches, overlayStyle, effectStrength)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Error processing HaramBlur projection frame", t)
        } finally {
            try {
                frameBitmap.recycle()
            } catch (_: Throwable) {
            }
            isFrameProcessing.set(false)
            checkAndDrainPendingSettledFrame()
        }
    }

    private fun releaseProjectionResources() {
        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {
        }
        virtualDisplay = null

        try {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        } catch (_: Throwable) {
        }
        imageReader = null

        try {
            mediaProjection?.stop()
        } catch (_: Throwable) {
        }
        mediaProjection = null

        try {
            lastCleanFrameBitmap?.recycle()
        } catch (_: Throwable) {
        }
        lastCleanFrameBitmap = null

        HaramBlurRuntimeBus.onEventOccurred = null
        workerHandler?.removeCallbacks(stationaryVerificationRunnable)
        workerHandler?.removeCallbacks(drainPendingRunnable)
        synchronized(pendingFrameLock) {
            try {
                pendingLatestBitmap?.recycle()
            } catch (_: Throwable) {
            }
            pendingLatestBitmap = null
        }
        hasPendingSettledFrame.set(false)

        regionTracker.clearAll()
        previousExteriorSig = null
        regionalWindowManager.hideAll()
    }

    private fun stopSelfCleanly() {
        releaseProjectionResources()
        regionalWindowManager.detach()
        HaramBlurRuntimeBus.setProjectionRunning(false)
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(PREFS_KEY_HARAMBLUR_ENABLED, false)
            .apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        releaseProjectionResources()
        regionalWindowManager.detach()
        moderationEngine.close()
        workerThread?.quitSafely()
        workerThread = null
        HaramBlurRuntimeBus.setProjectionRunning(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "AmnGaze Real-Time Regional Blur",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active while real-time face & figure blurring is running."
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildForegroundNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, HaramBlurProjectionService::class.java).apply {
            action = ACTION_STOP_PROJECTION
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_secure)
            .setContentTitle("AmnGaze Real-Time Blur Active")
            .setContentText("Regional face and figure protection is running.")
            .setContentIntent(openPending)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop Blur", stopPending)
            .build()
    }
}
