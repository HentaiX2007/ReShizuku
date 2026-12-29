package moe.shizuku.manager;

import android.app.ActivityThread;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Build;
import android.text.TextUtils;

import androidx.annotation.IntDef;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDelegate;

import java.lang.annotation.Retention;
import java.util.Locale;

import moe.shizuku.manager.utils.EmptySharedPreferencesImpl;
import moe.shizuku.manager.utils.EnvironmentUtils;

import static java.lang.annotation.RetentionPolicy.SOURCE;

public class ShizukuSettings {

    public static final String NAME = "settings";
    /** ADB pairing key lives in its own file so it is excluded from backups. */
    public static final String ADB_KEY_NAME = "adb_key";
    private static final String ADB_KEY_PREFERENCE_KEY = "adbkey";
    public static final String NIGHT_MODE = "night_mode";
    public static final String LANGUAGE = "language";
    public static final String KEEP_START_ON_BOOT = "start_on_boot";
    public static final String AUTO_RESUME = "auto_resume";
    public static final String WATCHDOG_ENABLED = "watchdog_enabled";
    public static final String WATCHDOG_USER_STOPPED = "watchdog_user_stopped";

    private static SharedPreferences sPreferences;
    private static SharedPreferences sAdbKeyPreferences;

    public static SharedPreferences getPreferences() {
        return sPreferences;
    }

    public static SharedPreferences getAdbKeyPreferences() {
        return sAdbKeyPreferences;
    }

    @NonNull
    private static Context getSettingsStorageContext(@NonNull Context context) {
        Context storageContext;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            storageContext = context.createDeviceProtectedStorageContext();
        } else {
            storageContext = context;
        }

        storageContext = new ContextWrapper(storageContext) {
            @Override
            public SharedPreferences getSharedPreferences(String name, int mode) {
                try {
                    return super.getSharedPreferences(name, mode);
                } catch (IllegalStateException e) {
                    // SharedPreferences in credential encrypted storage are not available until after user is unlocked
                    return new EmptySharedPreferencesImpl();
                }
            }
        };

        return storageContext;
    }

    public static void initialize(Context context) {
        if (sPreferences == null) {
            Context storageContext = getSettingsStorageContext(context);
            sPreferences = storageContext.getSharedPreferences(NAME, Context.MODE_PRIVATE);
            sAdbKeyPreferences = storageContext.getSharedPreferences(ADB_KEY_NAME, Context.MODE_PRIVATE);
            migrateAdbKey();
        }
    }

    /**
     * The ADB pairing key used to live in "settings.xml", which is listed in the backup rules.
     * Move it to its own file so it can never leave the device through backup or device transfer.
     * Existing pairings keep working because the value is carried over once.
     */
    private static void migrateAdbKey() {
        try {
            if (sPreferences.contains(ADB_KEY_PREFERENCE_KEY)) {
                String value = sPreferences.getString(ADB_KEY_PREFERENCE_KEY, null);
                if (value != null && !sAdbKeyPreferences.contains(ADB_KEY_PREFERENCE_KEY)) {
                    sAdbKeyPreferences.edit().putString(ADB_KEY_PREFERENCE_KEY, value).apply();
                }
                sPreferences.edit().remove(ADB_KEY_PREFERENCE_KEY).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    @IntDef({
            LaunchMethod.UNKNOWN,
            LaunchMethod.ROOT,
            LaunchMethod.ADB,
    })
    @Retention(SOURCE)
    public @interface LaunchMethod {
        int UNKNOWN = -1;
        int ROOT = 0;
        int ADB = 1;
    }

    @LaunchMethod
    public static int getLastLaunchMode() {
        return getPreferences().getInt("mode", LaunchMethod.UNKNOWN);
    }

    public static void setLastLaunchMode(@LaunchMethod int method) {
        getPreferences().edit().putInt("mode", method).apply();
    }

    /**
     * 无线调试自动启动 / 自动恢复开关（默认关闭）。
     */
    public static boolean getAutoResume() {
        return getPreferences().getBoolean(AUTO_RESUME, false);
    }

    public static void setAutoResume(boolean enabled) {
        getPreferences().edit().putBoolean(AUTO_RESUME, enabled).apply();
    }

    /**
     * 看门狗开关，关闭时不注册任何监听，行为与官方版一致（默认关闭）。
     */
    public static boolean isWatchdogEnabled() {
        return getPreferences().getBoolean(WATCHDOG_ENABLED, false);
    }

    public static void setWatchdogEnabled(boolean enabled) {
        getPreferences().edit().putBoolean(WATCHDOG_ENABLED, enabled).apply();
    }

    /**
     * 用户主动停止服务后置为 true，所有自动拉起路径（开机 / 自动恢复 / 看门狗）读到后都不再自动拉起，
     * 直到用户手动启动服务或重新打开某个自动开关。
     */
    public static boolean isWatchdogUserStopped() {
        return getPreferences().getBoolean(WATCHDOG_USER_STOPPED, false);
    }

    public static void setWatchdogUserStopped(boolean stopped) {
        getPreferences().edit().putBoolean(WATCHDOG_USER_STOPPED, stopped).apply();
    }

    @AppCompatDelegate.NightMode
    public static int getNightMode() {
        int defValue = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        if (EnvironmentUtils.isWatch(ActivityThread.currentActivityThread().getApplication())) {
            defValue = AppCompatDelegate.MODE_NIGHT_YES;
        }
        return getPreferences().getInt(NIGHT_MODE, defValue);
    }

    public static Locale getLocale() {
        String tag = getPreferences().getString(LANGUAGE, null);
        if (TextUtils.isEmpty(tag) || "SYSTEM".equals(tag)) {
            return Locale.getDefault();
        }
        return Locale.forLanguageTag(tag);
    }
}
