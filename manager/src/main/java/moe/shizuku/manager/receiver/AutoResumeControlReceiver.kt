package moe.shizuku.manager.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import moe.shizuku.manager.auto.AutoResume

/**
 * 允许外部自动化工具（例如通过 rish）打开/关闭无线调试自动恢复开关（#2853）。
 *
 * 广播是显式的，且只接受本应用自身、ADB shell、system 或 root 发送；
 * 发送方校验依赖 sentFromUid（API 34+），更早版本直接拒绝而不是猜。
 *
 * 用法（shell）：
 *   am broadcast -a moe.remixqq.shizuku.action.SET_AUTO_RESUME \
 *       -n moe.remixqq.shizuku/moe.shizuku.manager.receiver.AutoResumeControlReceiver \
 *       --ez enabled true
 */
class AutoResumeControlReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AutoResume.ACTION_SET_AUTO_RESUME) return

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            Log.w(AutoResume.TAG, "Rejected auto-resume control broadcast on pre-14 Android")
            setResultData("unsupported")
            return
        }

        val uid = sentFromUid
        val sentPackage = sentFromPackage
        if (!AutoResume.isAllowedControlSender(uid)) {
            Log.w(AutoResume.TAG, "Rejected auto-resume control broadcast from uid $uid ($sentPackage)")
            setResultData("forbidden:$uid:$sentPackage")
            return
        }

        val enabled = intent.getBooleanExtra(AutoResume.EXTRA_ENABLED, false)
        if (enabled) {
            when {
                !AutoResume.isSupported() -> {
                    Log.w(AutoResume.TAG, "Auto-resume enable rejected: unsupported Android version")
                    setResultData("unsupported")
                    return
                }
                !AutoResume.hasPermission(context) -> {
                    Log.w(AutoResume.TAG, "Auto-resume enable rejected: WRITE_SECURE_SETTINGS not granted")
                    setResultData("permission_required")
                    return
                }
                !AutoResume.hasStoredAdbKey() -> {
                    Log.w(AutoResume.TAG, "Auto-resume enable rejected: no stored ADB pairing key")
                    setResultData("pair_required")
                    return
                }
            }
        }
        AutoResume.setEnabled(context, enabled)
        Log.i(AutoResume.TAG, "Auto-resume ${if (enabled) "enabled" else "disabled"} via control broadcast")
        setResultCode(0)
        setResultData("ok")
    }
}
