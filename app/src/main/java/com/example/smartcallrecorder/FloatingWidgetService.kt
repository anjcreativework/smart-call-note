package com.example.smartcallrecorder

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import androidx.core.content.ContextCompat
import kotlin.math.abs

class FloatingWidgetService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var floatingButton: Button
    private lateinit var params: WindowManager.LayoutParams

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        floatingButton = Button(this).apply {
            text = if (RecordingService.isRecording) "STOP" else "REC"
            setBackgroundColor(Color.parseColor(if (RecordingService.isRecording) "#2E7D32" else "#C62828"))
            setTextColor(Color.WHITE)
            setPadding(24, 16, 24, 16)
        }

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 20
            y = 300
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        floatingButton.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX - (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(floatingButton, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val moved = abs(event.rawX - initialTouchX) > 10 || abs(event.rawY - initialTouchY) > 10
                    if (!moved) toggleRecording()
                    true
                }
                else -> false
            }
        }

        windowManager.addView(floatingButton, params)
    }

    private fun toggleRecording() {
        val intent = Intent(this, RecordingService::class.java)
        if (!RecordingService.isRecording) {
            intent.action = RecordingService.ACTION_START
            intent.putExtra(RecordingService.EXTRA_CATEGORY, "SocialCall")
            ContextCompat.startForegroundService(this, intent)
            floatingButton.text = "STOP"
            floatingButton.setBackgroundColor(Color.parseColor("#2E7D32"))
        } else {
            intent.action = RecordingService.ACTION_STOP
            startService(intent)
            floatingButton.text = "REC"
            floatingButton.setBackgroundColor(Color.parseColor("#C62828"))
        }
    }

    override fun onDestroy() {
        if (::floatingButton.isInitialized) {
            windowManager.removeView(floatingButton)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
