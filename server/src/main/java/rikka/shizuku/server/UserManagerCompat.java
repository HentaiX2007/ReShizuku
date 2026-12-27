package rikka.shizuku.server;

import android.content.pm.UserInfo;
import android.os.IBinder;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import rikka.hidden.compat.UserManagerApis;

/**
 * Compatibility layer for enumerating users.
 * <p>
 * {@code IUserManager.getUsers} changed its signature over time: it used to take a single
 * {@code excludeDying} boolean, later three booleans, and recent Android builds (including
 * Android 17) are back to one. hidden-compat 4.4.0 only tries the three-parameter form at runtime
 * on Android 30+, so on Android 17 the call fails and its wrapper falls back to user 0 only.
 * <p>
 * This resolves {@code getUsers} by reflection and tries both signatures, falling back to
 * hidden-compat where reflection is not possible.
 */
public final class UserManagerCompat {

    private static volatile IBinder sBinder;
    private static volatile Object sUm;
    private static volatile Method sGetUsers;

    private UserManagerCompat() {
    }

    /**
     * Returns the raw binder of a system service (e.g. "user", "package").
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
    public static List<UserInfo> getUsers(boolean excludePartial, boolean excludeDying, boolean excludePreCreated) {
        return getUsers(getServiceBinder("user"), excludePartial, excludeDying, excludePreCreated);
    }

    @NonNull
    @SuppressWarnings("unchecked")
    public static List<UserInfo> get(IBinder userService, boolean excludePartial, boolean excludeDying, boolean excludePreCreated) {
        if (userService == null) {
            return getLegacy(excludePartial, excludeDying, excludePreCreated);
        }
        try {
            Method method = sGetUsers;
            Object um = sUm;
            if (method == null || um == null || sBinder != userService) {
                Class<?> stub = Class.forName("android.os.IUserManager$Stub");
                um = stub.getMethod("asInterface", IBinder.class).invoke(null, userService);
                Class<?> iface = Class.forName("android.os.IUserManager");
                try {
                    method = iface.getMethod("getUsers", boolean.class, boolean.class, boolean.class);
                } catch (NoSuchMethodException e) {
                    // old and very recent builds only take excludeDying
                    method = iface.getMethod("getUsers", boolean.class);
                }
                sUm = um;
                sGetUsers = method;
                sBinder = userService;
            }
            Object result = method.getParameterCount() == 3
                    ? method.invoke(um, excludePartial, excludeDying, excludePreCreated)
                    : method.invoke(um, excludeDying);
            if (result != null) {
                return (List<UserInfo>) result;
            }
        } catch (Throwable ignored) {
            // fall through to the hidden-compat path
        }
        return getLegacy(excludePartial, excludeDying, excludePreCreated);
    }

    @NonNull
    public static Collection<Integer> getUserIdsNoThrow() {
        Set<Integer> result = new LinkedHashSet<>();
        for (UserInfo it : getUsers(true, true, true)) {
            if (it != null) {
                result.add(it.id);
            }
        }
        if (result.isEmpty()) {
            result.add(0);
        }
        return result;
    }

    @Nullable
    public static UserInfo getUserInfo(int userId) {
        try {
            IBinder service = getServiceBinder("user");
            if (service != null) {
                Class<?> stub = Class.forName("android.os.IUserManager$Stub");
                Object um = stub.getMethod("asInterface", IBinder.class).invoke(null, service);
                Method method = Class.forName("android.os.IUserManager").getMethod("getUserInfo", int.class);
                Object result = method.invoke(um, userId);
                if (result instanceof UserInfo) {
                    return (UserInfo) result;
                }
            }
        } catch (Throwable ignored) {
            // fall through to the hidden-compat path
        }
        try {
            return UserManagerApis.getUserInfo(userId);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @NonNull
    private static List<UserInfo> getLegacy(boolean excludePartial, boolean excludeDying, boolean excludePreCreated) {
        List<UserInfo> legacy = UserManagerApis.getUsersNoThrow(excludePartial, excludeDying, excludePreCreated);
        return legacy != null ? legacy : new ArrayList<>();
    }
}
