package moe.shizuku.manager.auto

import android.content.ContentResolver
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.adb.AdbClient
import moe.shizuku.manager.adb.AdbKey
import moe.shizuku.manager.adb.AdbMdns
import moe.shizuku.manager.adb.PreferenceAdbKeyStore
import moe.shizuku.manager.starter.Starter
import rikka.shizuku.Shizuku

/**
 * 统一的重启引擎：通过本机无线调试端口把 Shizuku server 拉起来。
 *
 * 自动恢复（#2853）、周期任务（#1945）与看门狗（#2689）共用这一套实现，保证行为一致：
 *
 * - 幂等：任意触发源都可以调用，server 存活时直接返回 true，不会重复拉起
 * - 不与人工操作抢跑：手动启动（StarterActivity）期间让位
 * - 用户手动停止后不自动拉起，直到手动启动或重新打开自动开关（#2689）
 * - 写 Settings.Global 失败时优雅降级，不崩溃（Android 17 需要 MANAGE_DEBUGGING，P0）
 */
object AutoResumeEngine {

    private const val TAG = AutoResume.TAG

    /** 启动命令的守卫输出标记：server 已存活时不执行 starter（#1945）。 */
    private const val ALREADY_RUNNING = "shizuku_already_running"

    /** server 进程名，见 manager/src/main/jni/starter.cpp 的 SERVER_NAME。 */
    private const val SERVER_PROCESS_NAME = "shizuku_server"

    private const val WAKE_LOCK_TIMEOUT_MS = 90_000L

    /** 防止开机广播、binder death、网络恢复等多个触发源同时拉起。 */
    private val mutex = Mutex()

    /**
     * 是否有手动启动正在进行（#2689）。
     *
     * 手动启动会先杀掉旧 server，这会触发 binder death；自动拉起必须让位给人为操作，
     * 否则会出现两次启动。StarterActivity 进入时置位、离开时清除。
     */
    @Volatile
    private var manualStartInProgress = false

    fun beginManualStart() {
        manualStartInProgress = true
    }

    fun endManualStart() {
        manualStartInProgress = false
    }

    fun isManualStartInProgress(): Boolean = manualStartInProgress

    /**
     * 尝试把 server 拉起来。server 存活时立刻返回 true。
     */
    suspend fun attempt(context: Context): Boolean {
        // AdbMdns 需要 Android 11+，低版本直接放弃
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        if (isServerAlive()) return true

        mutex.lock()
        try {
            if (manualStartInProgress) return false
            // 用户主动停止过服务，不自动拉起（#2689）
            if (ShizukuSettings.isWatchdogUserStopped()) return false
            if (isServerAlive()) return true

            val appContext = context.applicationContext
            val wakeLock = runCatching {
                appContext.getSystemService(PowerManager::class.java)
                    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Shizuku:auto-resume")
                    ?.apply { acquire(WAKE_LOCK_TIMEOUT_MS) }
            }.getOrNull()
            try {
                return withContext(Dispatchers.IO) {
                    attemptLocked(appContext)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Auto-resume attempt failed", t)
                return Shizuku.pingBinder()
            } finally {
                runCatching {
                    if (wakeLock?.isHeld == true) wakeLock.release()
                }
            }
        } finally {
            mutex.unlock()
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun attemptLocked(context: Context): Boolean {
        // Wi-Fi 断开时系统会把无线调试关掉，恢复网络后不会自己回来（#2689）。
        enableWirelessAdb(context)

        // 旧的 TLS 端口可能还被监听着，先直接试一次（#2853）。
        if (discoverAndStart(context, 8_000L)) return true

        // 重启后系统可能显示无线调试"已启用"，但 adbd 根本没有分配 TLS 监听。
        // 把设置关掉再打开，让系统分配一个会被 mDNS 广播出来的新端口（#2853）。
        val cr = context.contentResolver
        val enabled = isWirelessAdbEnabled(cr)
        Log.i(TAG, "Restarting wireless debugging (was enabled=$enabled)")
        if (enabled) {
            writeWirelessAdbEnabled(cr, false)
            delay(2_000L)
        }
        enableWirelessAdb(context)
        delay(3_000L)
        if (discoverAndStart(context, 25_000L)) return true
        return Shizuku.pingBinder()
    }

    /**
     * 打开无线调试。
     *
     * 所有写入都是尽力而为：Android 17 (API 37) 还需要 system-only 的 MANAGE_DEBUGGING，
     * 抛 SecurityException 时不能崩溃，此时无线调试可能本来就是开着的（P0）。
     */
    private fun enableWirelessAdb(context: Context) {
        if (!AutoResume.hasPermission(context)) return
        val cr = context.contentResolver
        try {
            Settings.Global.putInt(cr, "adb_wifi_enabled", 1)
            Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1)
            Settings.Global.putLong(cr, "adb_allowed_connection_time", 0L)
        } catch (_: SecurityException) {
            // Android 17 also requires the system-only MANAGE_DEBUGGING permission,
            // continue in case wireless debugging is already enabled
        }
    }

    private fun writeWirelessAdbEnabled(cr: ContentResolver, enabled: Boolean) {
        try {
            Settings.Global.putInt(cr, "adb_wifi_enabled", if (enabled) 1 else 0)
        } catch (_: SecurityException) {
            // Android 17 also requires the system-only MANAGE_DEBUGGING permission
        }
    }

    private fun isWirelessAdbEnabled(cr: ContentResolver): Boolean {
        return try {
            Settings.Global.getInt(cr, "adb_wifi_enabled", 0) == 1
        } catch (_: SecurityException) {
            true
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun discoverAndStart(context: Context, timeoutMs: Long): Boolean {
        val ports = Channel<Int>(Channel.UNLIMITED)
        val adbMdns = AdbMdns(context, AdbMdns.TLS_CONNECT) { port ->
            if (port > 0) ports.trySend(port)
        }
        val started = runCatching { adbMdns.start() }
            .onFailure { Log.w(TAG, "Unable to start mDNS discovery", it) }
            .isSuccess
        if (!started) return Shizuku.pingBinder()

        try {
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            while (true) {
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0) break
                val port = withTimeoutOrNull(remaining) { ports.receive() } ?: break
                if (startShizuku(port)) return true
                if (Shizuku.pingBinder()) return true
            }
        } finally {
            runCatching { adbMdns.stop() }
            ports.close()
        }
        return Shizuku.pingBinder()
    }

    private fun startShizuku(port: Int): Boolean {
        val key = try {
            AdbKey(PreferenceAdbKeyStore(ShizukuSettings.getAdbKeyPreferences()), "shizuku")
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to load ADB key", t)
            return false
        }
        // starter 会杀掉已有的 server，所以只有在没有 server 存活时才执行（#1945）。
        val command =
            "pidof $SERVER_PROCESS_NAME >/dev/null && echo $ALREADY_RUNNING || ${Starter.internalCommand}"
        val output = StringBuilder()
        val client = AdbClient("127.0.0.1", port, key)
        try {
            Log.i(TAG, "Connecting to local wireless debugging port $port")
            client.connect()
            client.shellCommand(command) { output.append(String(it)) }
        } catch (t: Throwable) {
            Log.w(TAG, "Local ADB connect failed on port $port: ${t.javaClass.simpleName}")
            return false
        } finally {
            runCatching { client.close() }
        }
        if (output.contains(ALREADY_RUNNING)) {
            Log.i(TAG, "$SERVER_PROCESS_NAME is already alive, not restarting")
        } else {
            Log.i(TAG, "Starter ran on port $port, waiting for the Shizuku binder")
        }
        return waitForBinder(10_000L)
    }

    /**
     * pingBinder() 为 false 有两种可能：server 真的没了，或本进程还没拿到 binder。
     * 多等一会再判断，避免把活着的 server 误杀重启（#1945、#2689）。
     */
    private fun isServerAlive(): Boolean {
        if (Shizuku.pingBinder()) return true
        return waitForBinder(500L)
    }

    private fun waitForBinder(timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (Shizuku.pingBinder()) return true
            try {
                Thread.sleep(250L)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        return Shizuku.pingBinder()
    }
}
