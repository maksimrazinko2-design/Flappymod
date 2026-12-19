package com.flappypilot.capture

import android.app.*
import android.content.Context
import android.content.Intent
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
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(41, notification())
        val code = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java) else intent?.getParcelableExtra(EXTRA_DATA)
        if (code != Activity.RESULT_OK || data == null) { stopSelf(); return START_NOT_STICKY }
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mgr.getMediaProjection(code, data)
        val dm = DisplayMetrics(); @Suppress("DEPRECATION") (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
        reader = ImageReader.newInstance(dm.widthPixels, dm.heightPixels, PixelFormat.RGBA_8888, 2)
        reader?.setOnImageAvailableListener({ src ->
            val image = try { src.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
            worker.execute {
                try {
                    val plane=image.planes[0]; val buffer=plane.buffer; val pixelStride=plane.pixelStride; val rowStride=plane.rowStride
                    val rowPadding=rowStride-pixelStride*image.width
                    val bmp=Bitmap.createBitmap(image.width+rowPadding/pixelStride,image.height,Bitmap.Config.ARGB_8888)
                    bmp.copyPixelsFromBuffer(buffer)
                    val frame=Bitmap.createBitmap(bmp,0,0,image.width,image.height); bmp.recycle()
                    val tap=FlightController.onFrame(frame); frame.recycle()
                    if(tap) GameTapService.instance?.tap() ?: run { FlightController.autopilotEnabled=false; FlightController.lastStatus="Нет AccessibilityService — автопилот выключен" }
                } catch (_: Exception) { FlightController.autopilotEnabled=false; FlightController.lastStatus="Ошибка кадра — безопасная остановка" }
                finally { image.close() }
            }
        }, null)
        display = projection?.createVirtualDisplay("FlappyPilotCapture",dm.widthPixels,dm.heightPixels,dm.densityDpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,reader?.surface,null,null)
        projection?.registerCallback(object: MediaProjection.Callback(){ override fun onStop(){ FlightController.autopilotEnabled=false; FlightController.lastStatus="Захват остановлен"; stopSelf() } },null)
        return START_NOT_STICKY
    }
    private fun notification(): Notification {
        val nm=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if(Build.VERSION.SDK_INT>=26) nm.createNotificationChannel(NotificationChannel("capture","FlappyPilot capture",NotificationManager.IMPORTANCE_LOW))
        return NotificationCompat.Builder(this,"capture").setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("FlappyPilot").setContentText("Захват экрана активен").setOngoing(true).build()
    }
    override fun onDestroy(){ FlightController.autopilotEnabled=false; display?.release(); reader?.close(); projection?.stop(); worker.shutdownNow(); super.onDestroy() }
    companion object { const val EXTRA_CODE="code"; const val EXTRA_DATA="data" }
}
