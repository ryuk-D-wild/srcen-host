package com.screenshare.host

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

/**
 * Application class for Screen Share Host.
 * Initializes notification channels required for foreground service.
 */
class ScreenShareApp : Application() {
    
    companion object {
        const val CHANNEL_ID = "screen_share_channel"
        const val CHANNEL_NAME = "Screen Sharing"
        const val CHANNEL_DESCRIPTION = "Shows when screen is being shared remotely"
    }
    
    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }
    
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = CHANNEL_DESCRIPTION
                setShowBadge(false)
            }
            
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.createNotificationChannel(channel)
        }
    }
}
