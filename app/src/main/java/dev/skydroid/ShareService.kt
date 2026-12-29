package dev.skydroid

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.MutableLiveData
import kotlin.math.roundToInt
import org.json.JSONObject
import org.webrtc.JavaI420Buffer
import org.webrtc.YuvHelper

/** A foreground service owns one projection, one peer and one control session. */
class ShareService : Service() {
    companion object {
        private const val CHANNEL = "screen-and-voice"
        private const val STOP = "dev.skydroid.STOP"
        internal val running = MutableLiveData<ShareService?>(null)
        internal val active get() = running.value
    }

    private val ui = Handler(Looper.getMainLooper())
    private val frames = HandlerThread("SkyDroid frames")
    private val lock = Any()
    private var call: LiveCall? = null
    private var controls: Controls? = null
    @Volatile private var streaming = false
    private val delegation = LiveDelegation()
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var last: Image? = null
    private var visible = true
    @Volatile private var ended = false
    private val off = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { end() }
    }
    private val events = object : MediaProjection.Callback() {
        override fun onStop() { end() }
        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            synchronized(lock) {
                visible = isVisible
                if (!visible) { last?.close(); last = null }
            }
        }
        override fun onCapturedContentResize(width: Int, height: Int) {
            if (!ended && display != null) runCatching { resize(width, height) }.onFailure { end() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Screen sharing", NotificationManager.IMPORTANCE_LOW))
        ContextCompat.registerReceiver(this, off, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onBind(intent: Intent?) = null


    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == STOP || ended) { end(); return START_NOT_STICKY }
        if (projection != null) return START_NOT_STICKY
        try {
            val stop = PendingIntent.getService(this, 1, Intent(this, ShareService::class.java)
                .setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
            val notification = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.dive_wave).setOngoing(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentTitle("SkyDroid · Screen and microphone")
                .setContentText("Live phone control with OpenAI")
                .addAction(0, "Stop session", stop).build()
            startForeground(90, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            check(configured && isUnlocked() && hasMic)
            val service = checkNotNull(Controls.instance)
            controls = service
            val data = requireNotNull(intent.getParcelableExtra<Intent>("grant"))
            val mp = requireNotNull(getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK, data))
            projection = mp
            mp.registerCallback(events, ui)
            frames.start()
            val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            resize(bounds.width(), bounds.height())
            running.value = this

            service.showControl(::end)
            val controller = object : LiveController {
                override suspend fun frame() = if (service.shareable) videoFrame() else null
                override fun event(value: JSONObject, send: (JSONObject) -> Boolean) {
                    if (!streaming || ended) return
                    val command = delegation.accept(value, SystemClock.elapsedRealtime()) ?: return
                    val action = LiveAction.parse(command)
                    if (action?.action == "stop") { end(); return }
                    fun valid() = !ended && service === Controls.instance &&
                        delegation.active(command, SystemClock.elapsedRealtime())
                    if (action == null || !valid()) {
                        if (valid()) delegation.result(command, "Unsupported request").forEach { send(it) }
                        return
                    }
                    service.execute(action, ::valid) { report ->
                        if (valid() && !delegation.result(command, report).all(send)) end()
                    }
                }
            }
            val live = LiveCall(applicationContext, status = {
                if (!ended) {
                    streaming = true
                    AssistantSetup.sessionReady(this)
                    service.listening()
                }
            }, transcript = {}, failed = { fail(it) }, controller = controller)
            call = live
            live.start()
        } catch (_: Exception) {
            fail("Could not start screen sharing.")
        } catch (_: LinkageError) {
            fail("WebRTC is unavailable on this device.")
        }
        return START_NOT_STICKY
    }

    private fun fail(message: String) {
        if (!ended) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        end()
    }

    private fun resize(width: Int, height: Int) {
        if (width < 2 || height < 2) return
        val scale = minOf(1.0, 1080.0 / maxOf(width, height))
        fun even(n: Int) = ((n * scale).roundToInt() / 2 * 2).coerceAtLeast(2)
        val w = even(width)
        val h = even(height)
        if (reader?.width == w && reader?.height == h) return
        val surface = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        val dpi = resources.configuration.densityDpi
        synchronized(lock) {
            last?.close()
            last = null
            reader?.close()
            reader = surface
        }
        surface.setOnImageAvailableListener({ r ->
            synchronized(lock) {
                if (!ended && reader === r) {
                    val image = runCatching { r.acquireLatestImage() }.getOrNull()
                    if (image != null) {
                        last?.close()
                        if (visible) last = image else { image.close(); last = null }
                    }
                }
            }
        }, Handler(frames.looper))
        val vd = display
        if (vd == null) {
            display = requireNotNull(projection?.createVirtualDisplay("SkyDroid screen", w, h, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface.surface, null, ui))
        } else {
            vd.resize(w, h, dpi)
            vd.surface = surface.surface
        }
    }

    internal fun videoFrame(): JavaI420Buffer? = synchronized(lock) {
        val image = last?.takeIf { !ended && visible && streaming } ?: return null
        val plane = image.planes.first()
        if (plane.pixelStride != 4) return null
        val buffer = JavaI420Buffer.allocate(image.width, image.height)
        YuvHelper.ABGRToI420(plane.buffer.duplicate(), plane.rowStride,
            buffer.dataY, buffer.strideY, buffer.dataU, buffer.strideU,
            buffer.dataV, buffer.strideV, image.width, image.height)
        buffer
    }

    internal fun end() {
        if (ended) return
        ended = true
        streaming = false
        delegation.close()
        controls?.hideControl()
        controls = null
        runCatching { call?.close() }
        call = null
        ui.removeCallbacksAndMessages(null)
        if (running.value === this) running.value = null
        val mp = projection
        projection = null
        runCatching { mp?.unregisterCallback(events) }
        runCatching { display?.release() }
        display = null
        synchronized(lock) {
            last?.close()
            last = null
            reader?.close()
            reader = null
        }
        runCatching { mp?.stop() }
        if (frames.isAlive) frames.quitSafely()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        end()
        unregisterReceiver(off)
        super.onDestroy()
    }
}
