package com.screenshare.host.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Base64
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.screenshare.host.MainActivity
import com.screenshare.host.R
import com.screenshare.host.ScreenShareApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * Foreground Service that captures the screen and streams it via WebSocket.
 * 
 * TRANSPARENCY FEATURES:
 * - Always shows visible notification while running
 * - Can be stopped from notification
 * - Requires explicit MediaProjection permission
 * 
 * PRIVACY FEATURES:
 * - No local storage of screen content
 * - Frames are encoded and discarded immediately
 * - User can stop at any time
 */
class ScreenCaptureService : Service() {
    
    companion object {
        private const val TAG = "ScreenCaptureService"
        private const val NOTIFICATION_ID = 1001
        
        const val ACTION_START = "com.screenshare.host.START"
        const val ACTION_STOP = "com.screenshare.host.STOP"
        
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_SERVER_URL = "server_url"
        const val EXTRA_SESSION_ID = "session_id"
        const val EXTRA_HOST_TOKEN = "host_token"
        
        // Quality settings
        private const val SCALE_FACTOR = 0.5f  // Scale down for bandwidth
        private const val JPEG_QUALITY = 70
        private const val FRAME_RATE = 15  // Target FPS
        private const val FRAME_INTERVAL_MS = 1000L / FRAME_RATE
    }
    
    private val binder = LocalBinder()
    private var statusListener: ((String) -> Unit)? = null
    
    // Screen capture components
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var isCapturing = false
    
    // Capture thread
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    
    // WebSocket
    private var webSocket: WebSocket? = null
    private val okHttpClient = OkHttpClient.Builder()
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    
    // Session info
    private var serverUrl: String = ""
    private var sessionId: String = ""
    private var hostToken: String = ""
    
    // Coroutine scope for async operations
    private val serviceScope = CoroutineScope(Dispatchers.IO + Job())
    
    // Screen dimensions
    private var screenWidth = 0
    private var screenHeight = 0
    private var screenDensity = 0
    
    // Frame timing
    private var lastFrameTime = 0L
    
    inner class LocalBinder : Binder() {
        fun getService(): ScreenCaptureService = this@ScreenCaptureService
    }
    
    override fun onBind(intent: Intent?): IBinder = binder
    
    override fun onCreate() {
        super.onCreate()
        initScreenMetrics()
    }
    
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                serverUrl = intent.getStringExtra(EXTRA_SERVER_URL) ?: ""
                sessionId = intent.getStringExtra(EXTRA_SESSION_ID) ?: ""
                hostToken = intent.getStringExtra(EXTRA_HOST_TOKEN) ?: ""
                
                if (resultData != null) {
                    startForegroundWithNotification()
                    startCapture(resultCode, resultData)
                }
            }
            ACTION_STOP -> {
                stopCapture()
                stopSelf()
            }
        }
        
        return START_NOT_STICKY
    }
    
    override fun onDestroy() {
        super.onDestroy()
        stopCapture()
        serviceScope.cancel()
    }
    
    private fun initScreenMetrics() {
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        
        // Scale down for bandwidth efficiency
        screenWidth = (metrics.widthPixels * SCALE_FACTOR).toInt()
        screenHeight = (metrics.heightPixels * SCALE_FACTOR).toInt()
        screenDensity = metrics.densityDpi
        
        Log.d(TAG, "Screen metrics: ${screenWidth}x${screenHeight}, density: $screenDensity")
    }
    
    private fun startForegroundWithNotification() {
        val notification = createNotification("Preparing to share screen...")
        startForeground(NOTIFICATION_ID, notification)
    }
    
    private fun createNotification(status: String): Notification {
        // Open app intent
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        
        // Stop intent
        val stopIntent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        
        return NotificationCompat.Builder(this, ScreenShareApp.CHANNEL_ID)
            .setContentTitle("Screen Sharing Active")
            .setContentText(status)
            .setSmallIcon(R.drawable.ic_screen_share)
            .setOngoing(true)
            .setContentIntent(openPendingIntent)
            .addAction(R.drawable.ic_stop, "Stop", stopPendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }
    
    private fun updateNotification(status: String) {
        val notification = createNotification(status)
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        notificationManager.notify(NOTIFICATION_ID, notification)
        
        statusListener?.invoke(status)
    }
    
    private fun startCapture(resultCode: Int, data: Intent) {
        if (isCapturing) return
        
        try {
            // Get MediaProjection
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = projectionManager.getMediaProjection(resultCode, data)
            
            if (mediaProjection == null) {
                updateNotification("Failed to get screen capture permission")
                stopSelf()
                return
            }
            
            // Register callback for projection stop
            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.d(TAG, "MediaProjection stopped")
                    stopCapture()
                }
            }, null)
            
            // Setup capture thread
            captureThread = HandlerThread("ScreenCapture").apply { start() }
            captureHandler = Handler(captureThread!!.looper)
            
            // Create ImageReader
            imageReader = ImageReader.newInstance(
                screenWidth,
                screenHeight,
                PixelFormat.RGBA_8888,
                2
            )
            
            // Create VirtualDisplay
            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "ScreenShare",
                screenWidth,
                screenHeight,
                screenDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface,
                null,
                captureHandler
            )
            
            isCapturing = true
            updateNotification("Connecting to server...")
            
            // Connect to WebSocket
            connectWebSocket()
            
        } catch (e: Exception) {
            Log.e(TAG, "Error starting capture", e)
            updateNotification("Error: ${e.message}")
            stopCapture()
        }
    }
    
    fun stopCapture() {
        isCapturing = false
        
        virtualDisplay?.release()
        virtualDisplay = null
        
        imageReader?.close()
        imageReader = null
        
        mediaProjection?.stop()
        mediaProjection = null
        
        webSocket?.close(1000, "User stopped sharing")
        webSocket = null
        
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
        
        Log.d(TAG, "Screen capture stopped")
    }
    
    private fun connectWebSocket() {
        val wsUrl = serverUrl
            .replace("http://", "ws://")
            .replace("https://", "wss://")
        
        Log.d(TAG, "Connecting to WebSocket: $wsUrl")
        
        val request = Request.Builder()
            .url(wsUrl)
            .build()
        
        webSocket = okHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d(TAG, "WebSocket connected")
                
                // Send host join message
                val joinMessage = JSONObject().apply {
                    put("type", "host-join")
                    put("sessionId", sessionId)
                    put("token", hostToken)
                }
                webSocket.send(joinMessage.toString())
            }
            
            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerMessage(text)
            }
            
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "WebSocket error", t)
                updateNotification("Connection error: ${t.message}")
                
                // Try to reconnect after delay
                serviceScope.launch {
                    kotlinx.coroutines.delay(5000)
                    if (isCapturing) {
                        connectWebSocket()
                    }
                }
            }
            
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "WebSocket closed: $code - $reason")
                updateNotification("Disconnected")
            }
        })
    }
    
    private fun handleServerMessage(message: String) {
        try {
            val json = JSONObject(message)
            when (json.getString("type")) {
                "host-joined" -> {
                    val viewerCount = json.optInt("viewerCount", 0)
                    updateNotification("Sharing to $viewerCount viewer(s)")
                    
                    // Start sending frames
                    startFrameCapture()
                }
                "viewer-count" -> {
                    val count = json.getInt("count")
                    updateNotification("Sharing to $count viewer(s)")
                }
                "error" -> {
                    val errorMsg = json.getString("message")
                    updateNotification("Error: $errorMsg")
                    Log.e(TAG, "Server error: $errorMsg")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing server message", e)
        }
    }
    
    private fun startFrameCapture() {
        imageReader?.setOnImageAvailableListener({ reader ->
            if (!isCapturing) return@setOnImageAvailableListener
            
            val now = System.currentTimeMillis()
            if (now - lastFrameTime < FRAME_INTERVAL_MS) {
                // Skip frame to maintain target FPS
                reader.acquireLatestImage()?.close()
                return@setOnImageAvailableListener
            }
            
            var image: Image? = null
            try {
                image = reader.acquireLatestImage()
                if (image != null) {
                    val bitmap = imageToBitmap(image)
                    if (bitmap != null) {
                        sendFrame(bitmap)
                        bitmap.recycle()
                    }
                    lastFrameTime = now
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error capturing frame", e)
            } finally {
                image?.close()
            }
        }, captureHandler)
    }
    
    private fun imageToBitmap(image: Image): Bitmap? {
        return try {
            val planes = image.planes
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * screenWidth
            
            val bitmap = Bitmap.createBitmap(
                screenWidth + rowPadding / pixelStride,
                screenHeight,
                Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)
            
            // Crop to actual screen size if needed
            if (rowPadding > 0) {
                val cropped = Bitmap.createBitmap(bitmap, 0, 0, screenWidth, screenHeight)
                bitmap.recycle()
                cropped
            } else {
                bitmap
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error converting image to bitmap", e)
            null
        }
    }
    
    private fun sendFrame(bitmap: Bitmap) {
        serviceScope.launch {
            try {
                // Encode to JPEG
                val outputStream = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, outputStream)
                val jpegBytes = outputStream.toByteArray()
                
                // Encode to Base64 with data URI
                val base64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
                val dataUri = "data:image/jpeg;base64,$base64"
                
                // Send via WebSocket
                val frameMessage = JSONObject().apply {
                    put("type", "screen-frame")
                    put("data", dataUri)
                }
                
                webSocket?.send(frameMessage.toString())
            } catch (e: Exception) {
                Log.e(TAG, "Error sending frame", e)
            }
        }
    }
    
    fun isCapturing(): Boolean = isCapturing
    
    fun setStatusListener(listener: (String) -> Unit) {
        statusListener = listener
    }
}
