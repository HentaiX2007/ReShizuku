package moe.shizuku.manager.watchdog

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import moe.shizuku.manager.ShizukuSettings
import rikka.shizuku.Shizuku

/**
 * 轻量后台服务，仅用于持有 binder death 监听（#2689）。
 *
 * 不是前台服务，不显示通知。网络触发由 [WatchdogBootstrap] 负责，
 * 因为 App 被广播在后台拉起时系统不允许 startService，Service 起不来。
 * 系统回收时监听随之失效，这是设计上接受的代价，周期性安全网仍可兜底。
 */
class WatchdogService : Service() {

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        if (!ShizukuSettings.isWatchdogEnabled()) return@OnBinderDeadListener
        if (ShizukuSettings.isWatchdogUserStopped()) return@OnBinderDeadListener
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@OnBinderDeadListener

        // 引擎内部是异步的，这里直接触发即可
        WatchdogCore.ensureServer(this@WatchdogService)
    }

    override fun onCreate() {
        super.onCreate()
        Shizuku.addBinderDeadListener(binderDeadListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!ShizukuSettings.isWatchdogEnabled()) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        Shizuku.removeBinderDeadListener(binderDeadListener)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        fun start(context: Context) {
            try {
                context.startService(Intent(context, WatchdogService::class.java))
            } catch (_: Throwable) {
                // 后台启动受限时静默放弃，WatchdogBootstrap 仍然有效
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, WatchdogService::class.java))
            } catch (_: Throwable) {
            }
        }
    }
}
