package moe.shizuku.manager.receiver

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.topjohnwu.superuser.Shell
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ShizukuSettings.LaunchMethod
import moe.shizuku.manager.auto.AutoResume
import moe.shizuku.manager.auto.AutoResumeScheduler
import moe.shizuku.manager.starter.Starter
import moe.shizuku.manager.utils.UserHandleCompat
import moe.shizuku.manager.watchdog.WatchdogCore
import rikka.shizuku.Shizuku

/**
 * 开机 / 升级后的启动入口。
 *
 * 启动路径（ADB 模式下全部默认关闭，由设置页开关控制）：
 * - auto_resume 开开：由 [AutoResumeService] 监督，负责开机启动、Wi-Fi 恢复与重试（#2853）
 * - 仅 watchdog 开开：静默拉起一次，无前台服务、无通知（#2689）
 * - root 模式：保持原有行为
 */
class BootCompleteReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_LOCKED_BOOT_COMPLETED
            && action != Intent.ACTION_BOOT_COMPLETED
            && action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        if (UserHandleCompat.myUserId() > 0) return

        Log.i(AppConstants.TAG, "BootCompleteReceiver: received $action")

        if (ShizukuSettings.getLastLaunchMode() == LaunchMethod.ROOT) {
            if (Shizuku.pingBinder()) return
            rootStart(context)
        } else if (AutoResume.isEnabled()) {
            if (AutoResume.canRun(context)) {
                AutoResumeScheduler.schedule(context)
                AutoResume.startService(context)
            } else {
                Log.w(AppConstants.TAG, "Auto-resume is enabled but its prerequisites are missing")
            }
        } else if (ShizukuSettings.isWatchdogEnabled()
            && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU // https://r.android.com/2128832
            && context.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
            && ShizukuSettings.getLastLaunchMode() == LaunchMethod.ADB
        ) {
            // 看门狗打开时开机静默拉起一次（#2689：幂等检查 server 存活，必要时用无线调试端口重拉）
            val pending = goAsync()
            WatchdogCore.ensureServer(context, ignoreSwitch = true) {
                pending.finish()
            }
        } else {
            Log.w(AppConstants.TAG, "No support start on boot")
        }
    }

    private fun rootStart(context: Context) {
        if (!Shell.getShell().isRoot) {
            //NotificationHelper.notify(context, AppConstants.NOTIFICATION_ID_STATUS, AppConstants.NOTIFICATION_CHANNEL_STATUS, R.string.notification_service_start_no_root)
            Shell.getCachedShell()?.close()
            return
        }

        Shell.cmd(Starter.internalCommand).exec()
    }
}
