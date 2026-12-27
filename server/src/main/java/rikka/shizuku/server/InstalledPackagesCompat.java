package rikka.shizuku.server;

import android.content.pm.PackageInfo;
import android.os.IBinder;

import androidx.annotation.NonNull;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;

import rikka.hidden.compat.PackageManagerApis;

/**
 * Compatibility layer for listing installed packages.
 * <p>
 * Android 17 (API 37) changed {@code IPackageManager.getInstalledPackages(long, int)} to return
 * {@code android.content.pm.PackageInfoList} instead of {@code ParceledListSlice}. The call
 * compiled into hidden-compat 4.4.0 no longer resolves at runtime and its "NoThrow" wrapper turns
 * the failure into an empty list. That made the manager show "0 authorized apps" with an empty
 * list and stopped the server from sending its binder to client apps at startup.
 * <p>
 * This resolves {@code getInstalledPackages} by reflection and reads {@code getList()} from
 * whichever list type comes back ({@code ParceledListSlice} or {@code PackageInfoList}), falling
 * back to hidden-compat on versions where reflection is not possible.
 */
public final class InstalledPackagesCompat {

    private static volatile IBinder sBinder;
    private static volatile Object sPm;
    private static volatile Method sMethod;

    private InstalledPackagesCompat() {
    }

    /**
     * Returns the raw binder of a system service (e.g. "package", "user").
     * Callers running in an app process should wrap it with {@code ShizukuBinderWrapper} so the
     * call is executed with the identity of the Shizuku server.
     */
    @SuppressWarnings("unused")
    public static IBinder getServiceBinder(String name) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            return (IBinder) sm.getMethod("getService", String.class).invoke(null, name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @NonNull
    public static List<PackageInfo> get(long flags, int userId) {
        return get(getServiceBinder("package"), flags, userId);
    }

    @NonNull
    @SuppressWarnings("unchecked")
    public static List<PackageInfo> get(IBinder packageService, long flags, int userId) {
        if (packageService == null) {
            return getLegacy(flags, userId);
        }
        try {
            Method method = sMethod;
            Object pm = sPm;
            if (method == null || pm == null || sBinder != packageService) {
                Class<?> stub = Class.forName("android.content.pm.IPackageManager$Stub");
                pm = stub.getMethod("asInterface", IBinder.class).invoke(null, packageService);
                Class<?> ipm = Class.forName("android.content.pm.IPackageManager");
                try {
                    method = ipm.getMethod("getInstalledPackages", long.class, int.class);
                } catch (NoSuchMethodException e) {
                    method = ipm.getMethod("getInstalledPackages", int.class, int.class);
                }
                sPm = pm;
                sMethod = method;
                sBinder = packageService;
            }
            Object result = method.getParameterTypes()[0] == long.class
                    ? method.invoke(pm, flags, userId)
                    : method.invoke(pm, (int) flags, userId);
            if (result != null) {
                // ParceledListSlice on Android 16 and older, PackageInfoList on Android 17+
                Object list = result.getClass().getMethod("getList").invoke(result);
                if (list != null) {
                    return (List<PackageInfo>) list;
                }
            }
        } catch (Throwable ignored) {
            // fall through to the hidden-compat path
        }
        return getLegacy(flags, userId);
    }

    @NonNull
    private static List<PackageInfo> getLegacy(long flags, int userId) {
        List<PackageInfo> legacy = PackageManagerApis.getInstalledPackagesNoThrow(flags, userId);
        return legacy != null ? legacy : Collections.emptyList();
    }
}
