
package com.flappypilot.capture

import android.app.*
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
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.flappypilot.accessibility.GameTapService
import com.flappypilot.control.FlightController
import java.util.concurrent.Executors

class ScreenCaptureService : Service() {

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private val worker = Executors.newSingleThreadExecutor()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    41,
                    notification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(41, notification())
            }

            val code = intent?.getIntExtra(
                EXTRA_CODE,
                Activity.RESULT_CANCELED
            ) ?: Activity.RESULT_CANCELED

            @Suppress("DEPRECATION")
            val data = if (Build.VERSION.SDK_INT >= 33) {
                intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
            } else {
                intent?.getParcelableExtra(EXTRA_DATA)
            }

            if (code != Activity.RESULT_OK || data == null) {
                FlightController.autopilotEnabled = false
                FlightController.lastStatus = "Разрешение захвата не получено"
                stopSelf()
                return START_NOT_STICKY
            }

            val manager = getSystemService(
                Context.MEDIA_PROJECTION_SERVICE
            ) as MediaProjectionManager

            projection = manager.getMediaProjection(code, data)

            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    FlightController.autopilotEnabled = false
                    FlightController.lastStatus = "Захват остановлен"
                    stopSelf()
                }
            }

            // На Android 14+ callback нужно зарегистрировать
            // до создания VirtualDisplay.
            projection?.registerCallback(callback, null)

            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager)
                .defaultDisplay.getRealMetrics(metrics)

            reader = ImageReader.newInstance(
                metrics.widthPixels,
                metrics.heightPixels,
                PixelFormat.RGBA_8888,
                2
            )

            reader?.setOnImageAvailableListener({ source ->
                val image = try {
                    source.acquireLatestImage()
                } catch (_: Exception) {
                    null
                } ?: return@setOnImageAvailableListener

                worker.execute {
                    try {
                        val plane = image.planes[0]
                        val buffer = plane.buffer
                        val pixelStride = plane.pixelStride
                        val rowStride = plane.rowStride
                        val rowPadding =
                            rowStride - pixelStride * image.width

                        val bitmap = Bitmap.createBitmap(
                            image.width + rowPadding / pixelStride,
                            image.height,
                            Bitmap.Config.ARGB_8888
                        )

                        bitmap.copyPixelsFromBuffer(buffer)

                        val frame = Bitmap.createBitmap(
                            bitmap,
                            0,
                            0,
                            image.width,
                            image.height
                        )

                        bitmap.recycle()

                        val tap = FlightController.onFrame(frame)
                        frame.recycle()

                        if (tap) {
                            if (GameTapService.instance != null) {
                                GameTapService.instance?.tap()
                            } else {
                                FlightController.autopilotEnabled = false
                                FlightController.lastStatus =
                                    "Нет AccessibilityService — автопилот выключен"
                            }
                        }
                    } catch (_: Exception) {
                        FlightController.autopilotEnabled = false
                        FlightController.lastStatus =
                            "Ошибка обработки кадра — остановка"
                    } finally {
                        image.close()
                    }
                }
            }, null)

            display = projection?.createVirtualDisplay(
                "FlappyPilotCapture",
                metrics.widthPixels,
                metrics.heightPixels,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader?.surface,
                null,
                null
            )

            FlightController.lastStatus = "Захват экрана запущен"

        } catch (e: Exception) {
            FlightController.autopilotEnabled = false
            FlightController.lastStatus =
                "Ошибка запуска захвата: ${e.javaClass.simpleName}"
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val manager =
            getSystemService(NOTIFICATION_SERVICE) as NotificationManager

        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(
                    "capture",
                    "FlappyPilot capture",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }

        return NotificationCompat.Builder(this, "capture")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("FlappyPilot")
            .setContentText("Захват экрана активен")
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        FlightController.autopilotEnabled = false
        display?.release()
        reader?.close()
        projection?.stop()
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
    }
}
