/*
 * Copyright (c) 2025 Ankitects Pty Ltd
 *
 * This program is free software; you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation; either version 3 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY
 * WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A
 * PARTICULAR PURPOSE. See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with
 * this program.  If not, see .
 */
package com.ichi2.anki.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.ichi2.anki.BuildConfig
import com.ichi2.anki.CollectionManager
import com.ichi2.anki.R
import com.ichi2.anki.libanki.Collection

/**
 * Foreground service that runs the HTTP server in the background
 * even when the app is minimized.
 */
class AnkiHttpService : Service() {
    companion object {
        private const val TAG = "AnkiHttpService"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "ankidroid_http_server"
        private const val PORT = BuildConfig.HTTP_PORT
        const val ACTION_START = "com.ichi2.anki.services.START_HTTP_SERVER"
        const val ACTION_STOP = "com.ichi2.anki.services.STOP_HTTP_SERVER"

        fun startService(context: Context) {
            val intent =
                Intent(context, AnkiHttpService::class.java).apply {
                    action = ACTION_START
                }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopService(context: Context) {
            val intent =
                Intent(context, AnkiHttpService::class.java).apply {
                    action = ACTION_STOP
                }
            context.startService(intent)
        }
    }

    private var httpServer: AnkiHttpServer? = null

    // Store results for each endpoint
    private val endpointResults =
        mutableMapOf(
            "/findCards" to "No calls yet",
            "/cardsInfo" to "No calls yet",
            "/recentlyReviewedCards" to "No calls yet",
        )

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "Service created")
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (httpServer?.isServerRunning() != true) {
                    startForegroundWithNotification()
                    startHttpServer()
                }
            }
            ACTION_STOP -> {
                stopHttpServer()
                stopSelf()
            }
        }
        // Restart service if killed by system
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopHttpServer()
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "Service destroyed")
        }
        super.onDestroy()
    }

    private fun startForegroundWithNotification() {
        createNotificationChannel()
        val notification = createNotification()
        startForeground(NOTIFICATION_ID, notification)
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "Service started in foreground")
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    "AnkiDroid HTTP Server",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Keeps the HTTP API server running in the background"
                    setShowBadge(false)
                }
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun createNotification(): Notification {
        // Intent to open the app when notification is tapped
        val pendingIntent =
            packageManager.getLaunchIntentForPackage(packageName)?.let { intent ->
                PendingIntent.getActivity(
                    this,
                    0,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            }

        // Stop action
        val stopIntent =
            Intent(this, AnkiHttpService::class.java).apply {
                action = ACTION_STOP
            }
        val stopPendingIntent =
            PendingIntent.getService(
                this,
                0,
                stopIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        // Build the content text with all endpoint results
        val contentText =
            buildString {
                append("Port: $PORT\n")
                endpointResults.forEach { (endpoint, result) ->
                    append("$endpoint: $result\n")
                }
            }.trimEnd()

        return NotificationCompat
            .Builder(this, CHANNEL_ID)
            .setContentTitle("AnkiDroid API Server")
            .setContentText("Running on port $PORT")
            .setStyle(
                NotificationCompat
                    .BigTextStyle()
                    .bigText(contentText),
            ).setSmallIcon(android.R.drawable.ic_dialog_info) // Replace with R.drawable.your_app_icon
            .setContentIntent(pendingIntent)
            .addAction(
                android.R.drawable.ic_delete,
                "Stop",
                stopPendingIntent,
            ).setOngoing(true)
            .build()
    }

    fun updateNotificationWithApiCall(
        endpoint: String,
        resultSummary: String,
    ) {
        // Update the result for this specific endpoint
        endpointResults[endpoint] = resultSummary

        // Recreate and update the notification with all endpoint results
        val notification = createNotification()
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.notify(NOTIFICATION_ID, notification)

        if (BuildConfig.DEBUG) {
            Log.d(TAG, "Notification updated: $endpoint - $resultSummary")
        }
    }

    private fun startHttpServer() {
        try {
            // Create collection getter that uses CollectionManager
            val collectionGetter: suspend () -> Collection = {
                CollectionManager.getColUnsafe()
            }

            httpServer = AnkiHttpServer(collectionGetter, PORT, this)
            httpServer?.startServer()
            if (BuildConfig.DEBUG) {
                Log.i(TAG, "HTTP server started successfully")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start HTTP server", e)
            stopSelf()
        }
    }

    private fun stopHttpServer() {
        httpServer?.stopServer()
        httpServer = null
        if (BuildConfig.DEBUG) {
            Log.i(TAG, "HTTP server stopped")
        }
    }
}
