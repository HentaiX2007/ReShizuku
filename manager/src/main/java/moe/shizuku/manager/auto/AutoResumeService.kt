package moe.shizuku.manager.auto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.MainActivity
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import rikka.shizuku.Shizuku

/**
 * 自动恢复的常驻监督服务（#2853）。
 *
 * 职责：在 auto_resume 开关打开期间保持对 server 状态的关注，
 * 通过 [AutoResumeEngine] 重启，并用一条低打扰的常驻通知告知用户它在做什么
 * （通知频道 IMPORTANCE_LOW、无声音、不弹出，附带"关闭"按钮）。
 *
 * 看门狗（#2689）与此相反：不是前台服务、不显示通知。
 */
class AutoResumeService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastState: String? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForegroundCompat(buildNotification(getString(R.string.notification_auto_resume_active)))
        registerNetworkCallback()
        scope.launch { runLoop() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == AutoResume.ACTION_DISABLE) {
            ShizukuSettings.setAutoResume(false)
            // 关闭时同时清除抑制标记，避免下次开启后失效（#2689）
            ShizukuSettings.setWatchdogUserStopped(false)
            AutoResumeScheduler.cancel(this)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!AutoResume.isEnabled()) {
            stopSelf()
            return START_NOT_STICKY
        }
        wake.trySend(Unit)
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterNetworkCallback()
        scope.cancel()
        runCatching {
            getSystemService(NotificationManager::class.java)?.cancel(AutoResume.NOTIFICATION_ID)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private suspend fun runLoop() {
        var backoffMs = 5_000L
        while (scope.isActive) {
            if (!AutoResume.isEnabled()) {
                stopSelf()
                return
            }
            if (Shizuku.pingBinder()) {
                setState("active")
                backoffMs = 5_000L
                withTimeoutOrNull(10_000L) { wake.receive() }
                continue
            }
            if (ShizukuSettings.isWatchdogUserStopped() || AutoResumeEngine.isManualStartInProgress()) {
                // 用户手动停止或正在手动启动，保持安静，等用户动作结束（#2689）
                setState("stopped")
                withTimeoutOrNull(30_000L) { wake.receive() }
                continue
            }
            if (!AutoResume.isSupported() || !AutoResume.hasPermission(this)) {
                setState("permission")
                withTimeoutOrNull(15_000L) { wake.receive() }
                continue
            }
            if (!AutoResume.hasStoredAdbKey()) {
                setState("pair")
                withTimeoutOrNull(60_000L) { wake.receive() }
                continue
            }
            if (!AutoResume.hasWifi(this)) {
                setState("wifi")
                withTimeoutOrNull(10_000L) { wake.receive() }
                continue
            }

            drainWake()
            setState("working")
            val ok = AutoResumeEngine.attempt(this)
            if (ok) {
                setState("active")
                backoffMs = 5_000L
            } else {
                setState("retry")
                val wait = backoffMs
                backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
                withTimeoutOrNull(wait) { wake.receive() }
            }
        }
    }

    private fun drainWake() {
        while (wake.tryReceive().isSuccess) {
            // 清掉积压的网络回调，避免连续切换无线调试（#2853）
        }
    }

    private fun setState(state: String) {
        if (state == lastState) return
        lastState = state
        val text = when (state) {
            "active" -> R.string.notification_auto_resume_active
            "working" -> R.string.notification_auto_resume_restarting
            "wifi" -> R.string.notification_auto_resume_waiting_wifi
            "permission" -> R.string.notification_auto_resume_permission
            "pair" -> R.string.notification_auto_resume_pair
            "stopped" -> R.string.notification_auto_resume_user_stopped
            else -> R.string.notification_auto_resume_retry
        }
        runCatching {
            getSystemService(NotificationManager::class.java)
                ?.notify(AutoResume.NOTIFICATION_ID, buildNotification(getString(text)))
        }
    }

    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        runCatching {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return@runCatching
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    wake.trySend(Unit)
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities,
                ) {
                    wake.trySend(Unit)
                }

                override fun onLinkPropertiesChanged(
                    network: Network,
                    linkProperties: LinkProperties,
                ) {
                    wake.trySend(Unit)
                }

                override fun onLost(network: Network) {
                    wake.trySend(Unit)
                }
            }
            cm.registerNetworkCallback(request, callback)
            networkCallback = callback
        }.onFailure {
            Log.w(AutoResume.TAG, "Unable to watch Wi-Fi state", it)
        }
    }

    private fun unregisterNetworkCallback() {
        val callback = networkCallback
        networkCallback = null
        if (callback == null) return
        runCatching {
            getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback)
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    AutoResume.NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(AutoResume.NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            // Android 12+ 可能拒绝后台启动前台服务；周期性安全网任务仍然存在。
            Log.w(AutoResume.TAG, "Unable to start foreground auto-resume service", t)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val disableIntent = Intent(this, AutoResumeService::class.java)
            .setAction(AutoResume.ACTION_DISABLE)
        val disable = PendingIntent.getService(
            this,
            1,
            disableIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, AutoResume.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_system_icon)
            .setContentTitle(getString(R.string.notification_auto_resume_title))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.notification_auto_resume_turn_off), disable)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(AutoResume.CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            AutoResume.CHANNEL_ID,
            getString(R.string.notification_channel_auto_resume),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_auto_resume_description)
            setSound(null, null)
            setShowBadge(false)
            setAllowBubbles(false)
        }
        manager.createNotificationChannel(channel)
    }
}
