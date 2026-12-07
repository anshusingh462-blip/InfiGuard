package com.infiguard.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.*
import android.widget.Button
import android.widget.TextView
import com.infiguard.app.R
import com.infiguard.app.data.LocalDb

object CallerOverlayManager {
    private var overlayView: View? = null

    fun showScamAlert(context: Context, title: String, message: String) {
        show(context, "Security Shield", title, isWarning = true, subtitle = message)
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private val mainHandler = Handler(Looper.getMainLooper())

    fun show(context: Context, phoneE164: String, displayName: String, isWarning: Boolean, subtitle: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { show(context.applicationContext, phoneE164, displayName, isWarning, subtitle) }
            return
        }
        if (!Settings.canDrawOverlays(context)) {
            showHeadsUpFallbackNotification(context, phoneE164, displayName, isWarning, subtitle)
            return
        }
        dismiss(context)

        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val view = LayoutInflater.from(context).inflate(R.layout.overlay_caller_card, null)

        val seniorMode = context.applicationContext
            .getSharedPreferences("infiguard_prefs", Context.MODE_PRIVATE)
            .getBoolean("senior_mode", false)
        val tvName = view.findViewById<TextView>(R.id.tvCallerName).apply {
            text = displayName
            if (seniorMode) setTextSize(TypedValue.COMPLEX_UNIT_SP, 25f)
        }
        val tvNum = view.findViewById<TextView>(R.id.tvCallerNumber).apply {
            text = phoneE164
            if (seniorMode) setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        }
        view.findViewById<TextView>(R.id.tvCallerSubtitle).apply {
            text = subtitle
            if (seniorMode) setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        }
        view.setBackgroundResource(if (isWarning) R.drawable.bg_overlay_warn else R.drawable.bg_overlay_normal)

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 140
        }

        var initialY = 0
        var initialTouchY = 0f
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { initialY = params.y; initialTouchY = event.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    wm.updateViewLayout(view, params); true
                }
                else -> false
            }
        }

        view.findViewById<Button>(R.id.btnDetails).setOnClickListener {
            dismiss(context)
            context.startActivity(Intent(context, CallDetailPopupActivity::class.java).apply {
                putExtra("extra_e164", phoneE164)
                putExtra("extra_name", displayName)
                putExtra("extra_subtitle", subtitle)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
        view.findViewById<Button>(R.id.btnDismiss).setOnClickListener { dismiss(context) }
        view.findViewById<Button>(R.id.btnLocalBlock).setOnClickListener {
            LocalDb.addLocalBlockAsync(phoneE164)
            dismiss(context)
        }

        runCatching { wm.addView(view, params); overlayView = view }
            .onFailure { showHeadsUpFallbackNotification(context, phoneE164, displayName, isWarning, subtitle) }
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (km?.isKeyguardLocked == true) {
            showHeadsUpFallbackNotification(context, phoneE164, displayName, isWarning, subtitle)
        }
    }


    private fun showHeadsUpFallbackNotification(
        context: Context,
        phoneE164: String,
        displayName: String,
        isWarning: Boolean,
        subtitle: String
    ) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channelId = "infiguard_caller_id"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(channelId, "Caller ID Alerts", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Shows caller details when overlay permission is restricted"
                }
                nm.createNotificationChannel(ch)
            }
            val detailIntent = Intent(context, CallDetailPopupActivity::class.java).apply {
                putExtra("extra_e164", phoneE164)
                putExtra("extra_name", displayName)
                putExtra("extra_subtitle", subtitle)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val pi = PendingIntent.getActivity(
                context,
                phoneE164.hashCode(),
                detailIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val title = if (isWarning) "⚠ $displayName ($phoneE164)" else "$displayName ($phoneE164)"
            val notif = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(subtitle)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(1042, notif)
        }
    }

    fun dismiss(context: Context) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { dismiss(context.applicationContext) }
            return
        }
        val view = overlayView ?: return
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        runCatching { wm.removeViewImmediate(view) }
        overlayView = null
    }
}
