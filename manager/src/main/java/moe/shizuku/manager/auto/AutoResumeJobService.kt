package moe.shizuku.manager.auto

import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import moe.shizuku.manager.ShizukuSettings
import rikka.shizuku.Shizuku

/**
 * 周期性安全网任务（#2853 + #1945）：
 * 进程被 OEM 杀掉、开机广播丢失时仍然每 15 分钟获得一次恢复机会。
 */
class AutoResumeJobService : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters): Boolean {
        if (!AutoResume.isEnabled()) return false
        scope.launch {
            var success = false
            try {
                if (!Shizuku.pingBinder()
                    && !ShizukuSettings.isWatchdogUserStopped()
                    && AutoResume.canRun(this@AutoResumeJobService)
                    && AutoResume.hasWifi(this@AutoResumeJobService)
                ) {
                    success = AutoResumeEngine.attempt(this@AutoResumeJobService)
                } else {
                    success = Shizuku.pingBinder()
                }
            } catch (t: Throwable) {
                Log.w(AutoResume.TAG, "Auto-resume job failed", t)
            } finally {
                // 上报失败才会走 backoff 重试（#1945）
                jobFinished(params, !success)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        scope.coroutineContext.cancelChildren()
        return AutoResume.isEnabled()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
