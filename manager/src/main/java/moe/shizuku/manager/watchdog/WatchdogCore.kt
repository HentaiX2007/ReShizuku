package moe.shizuku.manager.watchdog

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.auto.AutoResumeEngine

/**
 * 看门狗核心逻辑（#2689）。
 *
 * 只做一件事：检查 Shizuku server 是否存活，不存活时尝试通过本机无线调试端口重新拉起。
 * 实际的重启动作统一委托给 [AutoResumeEngine]，与自动恢复共用同一套防护：
 * 幂等、必要时用无线调试端口重拉、不与手动启动抢跑、用户手动停止后不自动拉起、
 * 写 Settings.Global 失败时优雅降级（P0）。
 *
 * 设计约束：
 * - 幂等：任意触发源都可以调用，server 存活时直接返回
 * - 不重试：单次调用只做一轮尝试，退避重试由调用方决定
 * - 静默：失败不通知、不弹窗、不写任何用户可见状态
 */
object WatchdogCore {

    private const val TAG = "WatchdogCore"

    /**
     * @param ignoreSwitch true 表示忽略看门狗开关，用于调用方已自行判断开关的路径（如开机）
     * @param onFinished 一次恢复尝试结束（无论成败）时回调，用于 BroadcastReceiver.goAsync()
     */
    fun ensureServer(context: Context, ignoreSwitch: Boolean = false, onFinished: (() -> Unit)? = null) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onFinished?.invoke()
            return
        }
        if (!ignoreSwitch && !ShizukuSettings.isWatchdogEnabled()) {
            onFinished?.invoke()
            return
        }
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            tryEnsureServer(appContext)
            onFinished?.invoke()
        }
    }

    /**
     * 同步执行一次恢复尝试（内部仍可能等待 mDNS 探测），供带退避重试的调用方使用。
     */
    suspend fun tryEnsureServer(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        try {
            AutoResumeEngine.attempt(context.applicationContext)
        } catch (t: Throwable) {
            Log.w(TAG, "ensureServer failed", t)
        }
    }
}
