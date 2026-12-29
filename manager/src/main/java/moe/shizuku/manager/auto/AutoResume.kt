package moe.shizuku.manager.auto

import android.Manifest
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.LaunchMethod
import moe.shizuku.manager.adb.PreferenceAdbKeyStore
import moe.shizuku.manager.receiver.BootCompleteReceiver

/**
 * 无线调试自动启动 / 自动恢复的共享入口（基于 #2853，叠加 #1945 的开机自启动加固
 * 与 #2689 的"用户手动停止后不自动拉起"规则）。
 *
 * 这个 fork 已改名：applicationId 为 moe.remixqq.shizuku，因此这里新增的广播 action
 * 都使用该包名（上游 #2853 使用 moe.shizuku.manager）。
 *
 * 功能（全部默认关闭，由设置页开关控制）：
 * - 开机后通过无线调试自动启动 Shizuku
 * - Wi-Fi 恢复 / server 断开后自动恢复
 * - 周期性安全网任务，避免 OEM 杀进程后停摆
 */
object AutoResume {

    const val TAG = "ShizukuAutoResume"
    const val CHANNEL_ID = "shizuku_auto_resume"
    const val NOTIFICATION_ID = 1002

    /** 周期安全网任务与一次性重试任务（#1945）。 */
    const val JOB_ID_PERIODIC = 1002
    const val JOB_ID_ONESHOT = 1003

    // 注意：这是本功能新增的 action，不是 rikka.shizuku 协议常量。
    const val ACTION_SET_AUTO_RESUME = "moe.remixqq.shizuku.action.SET_AUTO_RESUME"
    const val ACTION_RESUME = "moe.remixqq.shizuku.action.AUTO_RESUME_START"
    const val ACTION_DISABLE = "moe.remixqq.shizuku.action.AUTO_RESUME_DISABLE"
    const val EXTRA_ENABLED = "enabled"

    private const val WRITE_SECURE_SETTINGS = Manifest.permission.WRITE_SECURE_SETTINGS

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun isEnabled(): Boolean = ShizukuSettings.getAutoResume()

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun hasStoredAdbKey(): Boolean =
        PreferenceAdbKeyStore(ShizukuSettings.getAdbKeyPreferences()).hasKey()

    fun canRun(context: Context): Boolean =
        isSupported() && hasPermission(context) && hasStoredAdbKey()

    /** 无线调试只需要一条 Wi-Fi 链路，不要求能上网（#1945）。 */
    fun hasWifi(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        cm.allNetworks.any {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }.getOrDefault(false)

    fun setEnabled(context: Context, enabled: Boolean) {
        ShizukuSettings.setAutoResume(enabled)
        if (enabled) {
            // 显式打开开关即代表用户要求自动拉起，解除"手动停止"抑制（#2689）。
            ShizukuSettings.setWatchdogUserStopped(false)
            if (ShizukuSettings.getLastLaunchMode() == LaunchMethod.UNKNOWN) {
                ShizukuSettings.setLastLaunchMode(LaunchMethod.ADB)
            }
            // 自动启动依赖开机广播，确保 receiver 是启用状态。
            val receiver = ComponentName(context, BootCompleteReceiver::class.java)
            runCatching {
                context.packageManager.setComponentEnabledSetting(
                    receiver,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
            AutoResumeScheduler.schedule(context)
            startService(context)
        } else {
            stopService(context)
            AutoResumeScheduler.cancel(context)
        }
    }

    fun startService(context: Context) {
        if (!isEnabled()) return
        val intent = Intent(context, AutoResumeService::class.java).setAction(ACTION_RESUME)
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (t: Throwable) {
            // 起不来也无妨，周期性安全网任务仍然存在（#2853）。
            Log.w(TAG, "Unable to start auto-resume service; periodic job remains", t)
        }
    }

    fun stopService(context: Context) {
        runCatching { context.stopService(Intent(context, AutoResumeService::class.java)) }
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
    }

    /**
     * 控制广播只接受本应用自身、ADB shell、system 或 root 发送。
     * （#2853 还额外放行了它的配套 Termux Console 包，本 fork 没有该配套应用。）
     */
    fun isAllowedControlSender(uid: Int): Boolean {
        return uid == Process.myUid()
                || uid == Process.SHELL_UID
                || uid == Process.SYSTEM_UID
                || uid == 0
    }
}

/**
 * 周期性安全网：开机/进程被杀后仍然能触发一次恢复尝试（#1945）。
 */
object AutoResumeScheduler {

    private const val PERIOD_MS = 15 * 60 * 1000L

    fun schedule(context: Context) {
        // setRequiredNetwork(NetworkRequest) 需要 Android 8+，AdbMdns 需要 Android 11+
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        val component = ComponentName(context, AutoResumeJobService::class.java)
        // 无线调试只需要 Wi-Fi，不联网的 Wi-Fi 也要能触发（#1945）。
        val wifi = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val periodic = JobInfo.Builder(AutoResume.JOB_ID_PERIODIC, component)
            .setRequiredNetwork(wifi)
            .setPersisted(true)
            .setPeriodic(PERIOD_MS)
            .build()
        val oneshot = JobInfo.Builder(AutoResume.JOB_ID_ONESHOT, component)
            .setRequiredNetwork(wifi)
            .setPersisted(true)
            .setMinimumLatency(0)
            .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .build()

        // 重复 schedule 同一个 id 会打断正在执行的任务（#1945），
        // 只在 pending job 的网络约束发生变化时才重新安排。
        for (job in listOf(periodic, oneshot)) {
            if (scheduler.getPendingJob(job.id)?.requiredNetwork == job.requiredNetwork) continue
            runCatching { scheduler.schedule(job) }
                .onFailure { Log.w(AutoResume.TAG, "Unable to schedule auto-resume job ${job.id}", it) }
        }
    }

    fun cancel(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        runCatching {
            scheduler.cancel(AutoResume.JOB_ID_PERIODIC)
            scheduler.cancel(AutoResume.JOB_ID_ONESHOT)
        }
    }
}
