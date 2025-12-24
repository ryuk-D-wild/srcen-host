package com.screenshare.host

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.screenshare.host.databinding.ActivityMainBinding
import com.screenshare.host.service.ScreenCaptureService

/**
 * Main Activity for Screen Share Host.
 * 
 * Provides UI for:
 * - Entering server URL and session credentials
 * - Starting/stopping screen sharing
 * - Displaying connection status
 * 
 * TRANSPARENCY: All sharing is explicitly user-initiated with visible status.
 */
class MainActivity : AppCompatActivity() {
    
    private lateinit var binding: ActivityMainBinding
    private var screenCaptureService: ScreenCaptureService? = null
    private var isServiceBound = false
    
    // Service connection
    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as ScreenCaptureService.LocalBinder
            screenCaptureService = binder.getService()
            isServiceBound = true
            updateUI()
            
            // Listen for status changes
            screenCaptureService?.setStatusListener { status ->
                runOnUiThread { updateStatusDisplay(status) }
            }
        }
        
        override fun onServiceDisconnected(name: ComponentName?) {
            screenCaptureService = null
            isServiceBound = false
            updateUI()
        }
    }
    
    // Media Projection request launcher
    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            startScreenCapture(result.resultCode, result.data!!)
        } else {
            Toast.makeText(this, "Screen capture permission denied", Toast.LENGTH_SHORT).show()
            updateUI()
        }
    }
    
    // Notification permission launcher (Android 13+)
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            requestMediaProjection()
        } else {
            Toast.makeText(this, "Notification permission required", Toast.LENGTH_SHORT).show()
        }
    }
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        
        setupUI()
    }
    
    override fun onStart() {
        super.onStart()
        // Bind to service if it's running
        Intent(this, ScreenCaptureService::class.java).also { intent ->
            bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        }
    }
    
    override fun onStop() {
        super.onStop()
        if (isServiceBound) {
            unbindService(serviceConnection)
            isServiceBound = false
        }
    }
    
    private fun setupUI() {
        // Start button
        binding.btnStartSharing.setOnClickListener {
            if (validateInput()) {
                checkPermissionsAndStart()
            }
        }
        
        // Stop button
        binding.btnStopSharing.setOnClickListener {
            stopScreenCapture()
        }
        
        // Info button
        binding.btnInfo.setOnClickListener {
            showInfoDialog()
        }
        
        updateUI()
    }
    
    private fun validateInput(): Boolean {
        val serverUrl = binding.etServerUrl.text.toString().trim()
        val sessionId = binding.etSessionId.text.toString().trim()
        val hostToken = binding.etHostToken.text.toString().trim()
        
        if (serverUrl.isEmpty()) {
            binding.etServerUrl.error = "Server URL required"
            return false
        }
        
        if (sessionId.isEmpty() || sessionId.length != 8) {
            binding.etSessionId.error = "Enter 8-character session ID"
            return false
        }
        
        if (hostToken.isEmpty()) {
            binding.etHostToken.error = "Host token required"
            return false
        }
        
        return true
    }
    
    private fun checkPermissionsAndStart() {
        // Check notification permission on Android 13+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        
        requestMediaProjection()
    }
    
    private fun requestMediaProjection() {
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }
    
    private fun startScreenCapture(resultCode: Int, data: Intent) {
        val serverUrl = binding.etServerUrl.text.toString().trim()
        val sessionId = binding.etSessionId.text.toString().trim().uppercase()
        val hostToken = binding.etHostToken.text.toString().trim()
        
        val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ScreenCaptureService.ACTION_START
            putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
            putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
            putExtra(ScreenCaptureService.EXTRA_SERVER_URL, serverUrl)
            putExtra(ScreenCaptureService.EXTRA_SESSION_ID, sessionId)
            putExtra(ScreenCaptureService.EXTRA_HOST_TOKEN, hostToken)
        }
        
        ContextCompat.startForegroundService(this, serviceIntent)
        
        // Bind to service
        Intent(this, ScreenCaptureService::class.java).also { intent ->
            bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        }
        
        Toast.makeText(this, "Starting screen share...", Toast.LENGTH_SHORT).show()
    }
    
    private fun stopScreenCapture() {
        screenCaptureService?.stopCapture()
        
        val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ScreenCaptureService.ACTION_STOP
        }
        startService(serviceIntent)
        
        updateUI()
    }
    
    private fun updateUI() {
        val isCapturing = screenCaptureService?.isCapturing() == true
        
        binding.apply {
            // Show/hide appropriate sections
            inputSection.visibility = if (isCapturing) View.GONE else View.VISIBLE
            statusSection.visibility = if (isCapturing) View.VISIBLE else View.GONE
            
            btnStartSharing.visibility = if (isCapturing) View.GONE else View.VISIBLE
            btnStopSharing.visibility = if (isCapturing) View.VISIBLE else View.GONE
        }
    }
    
    private fun updateStatusDisplay(status: String) {
        binding.tvStatus.text = status
        updateUI()
    }
    
    private fun showInfoDialog() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("About Screen Sharing")
            .setMessage("""
                This app allows you to share your screen to remote viewers.
                
                • Screen capture requires your explicit permission
                • A visible notification will always show during sharing
                • You can stop sharing at any time
                • No data is stored - only streamed
                
                For legitimate use only (your own devices, testing, support).
            """.trimIndent())
            .setPositiveButton("Got it", null)
            .show()
    }
}
