package com.kxxy.gmsfree;

import android.content.Context;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * GMS Free —— 通用「去 Google 依赖」LSPosed 模块。
 *
 * 定位：给任意勾选了作用域的 App 在运行时提供「无 GMS 设备」的行为，
 * 而不是逐个 App 写死 hook 点：
 *   1) GMS 可用性探测一律返回 SERVICE_MISSING，让 App 走已有的降级分支；
 *   2) Firebase Messaging 的取 token / 订阅 / 发送返回失败或成功的 Task 桩；
 *   3) Java 层 DNS 解析拦截 Google / Firebase 遥测与控制域名。
 *
 * 只作用于 LSPosed 勾选的 App 进程，不改 APK、不改系统分区。
 */
public class Hook implements IXposedHookLoadPackage {

    private static final String TAG = "GMSFree: ";
    private static final String SELF_PKG = "com.kxxy.gmsfree";
    /** ConnectionResult.SERVICE_MISSING */
    private static final int GMS_MISSING = 1;

    private static boolean hooked = false;
    private static final Set<String> logged = Collections.synchronizedSet(new HashSet<String>());

    /** 命中的域名（等于该后缀或以 .后缀 结尾）会被拒绝解析。 */
    private static final String[] BLOCKED_SUFFIXES = {
            "googleapis.com", "google.com", "googleplay.com",
            "google.co.jp", "google.co.kr", "google.co.uk", "google.com.hk",
            "google.com.tw", "google.com.sg", "google.com.au", "google.de", "google.fr",
            "gstatic.com", "googleusercontent.com",
            "googlesyndication.com", "googleadservices.com", "doubleclick.net",
            "google-analytics.com", "googletagmanager.com", "admob.com",
            "gvt1.com", "gvt2.com", "withgoogle.com",
            "firebaseio.com", "crashlytics.com", "app-measurement.com"
    };

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.packageName == null) return;
        if (SELF_PKG.equals(lpparam.packageName)) return;
        if ("android".equals(lpparam.packageName)) return;
        if ("com.android.systemui".equals(lpparam.packageName)) return;
        if (hooked) return;
        hooked = true;

        XposedBridge.log(TAG + "active in " + lpparam.packageName
                + " process=" + lpparam.processName);
        ClassLoader cl = lpparam.classLoader;

        hookGmsAvailability(cl);
        hookDns();
        hookFirebaseMessaging(cl);
        hookPairipLicenseCheck(cl);
    }

    // ------------------------------------------------------- Pairip (Play License)
    /**
     * 部分 App 用 Google Pairip / Play License 校验（com.pairip.licensecheck.*），
     * 无 GMS 或 Play 被禁用时会弹错误页并退出。这里跳过 LicenseClient 的校验入口，
     * 并拦截它的错误对话框启动，让 App 直接按未校验路径继续运行。
     */
    private static void hookPairipLicenseCheck(ClassLoader cl) {
        Class<?> lc = XposedHelpers.findClassIfExists(
                "com.pairip.licensecheck.LicenseClient", cl);
        if (lc == null) return;
        try {
            XposedBridge.hookAllMethods(lc, "initializeLicenseCheck", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(null);
                    logOnce("pairip: skip initializeLicenseCheck");
                }
            });
            XposedBridge.hookAllMethods(lc, "startErrorDialogActivity", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(null);
                    logOnce("pairip: blocked error dialog");
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook fail LicenseClient: " + t);
        }
    }

    // ------------------------------------------------------------------ GMS
    private static void hookGmsAvailability(ClassLoader cl) {
        String[] classes = {
                "com.google.android.gms.common.GoogleApiAvailability",
                "com.google.android.gms.common.GoogleApiAvailabilityLight",
                "com.google.android.gms.common.GooglePlayServicesUtil",
                "com.google.android.gms.common.GooglePlayServicesUtilLight",
                "com.google.android.gms.common.util.PlayServicesUtilLight",
        };
        for (String name : classes) {
            Class<?> c = XposedHelpers.findClassIfExists(name, cl);
            if (c == null) continue;

            try {
                XposedBridge.hookAllMethods(c, "isGooglePlayServicesAvailable", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length > 0
                                && param.args[0] instanceof Context) {
                            param.setResult(GMS_MISSING);
                        }
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + "hook fail " + name + ".isGooglePlayServicesAvailable: " + t);
            }

            try {
                final Object no = Boolean.FALSE;
                XposedBridge.hookAllMethods(c, "isUserResolvableError", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(no);
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + "hook fail " + name + ".isUserResolvableError: " + t);
            }
        }

        Class<?> cr = XposedHelpers.findClassIfExists(
                "com.google.android.gms.common.ConnectionResult", cl);
        if (cr != null) {
            hookConstResult(cr, "isSuccess", Boolean.FALSE);
            hookConstResult(cr, "hasResolution", Boolean.FALSE);
        }
    }

    private static void hookConstResult(Class<?> clazz, String name, Object result) {
        final Object r = result;
        try {
            XposedBridge.hookAllMethods(clazz, name, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(r);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook fail " + clazz.getName() + "." + name + ": " + t);
        }
    }

    // ------------------------------------------------------------------ DNS
    private static void hookDns() {
        hookInetAddress("getAllByName");
        hookInetAddress("getByName");
    }

    private static void hookInetAddress(String methodName) {
        try {
            XposedBridge.hookAllMethods(InetAddress.class, methodName, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null) return;
                    for (Object arg : param.args) {
                        if (arg instanceof String) {
                            String host = (String) arg;
                            if (isBlockedHost(host)) {
                                logOnce("dns-block " + host);
                                param.setThrowable(new UnknownHostException(
                                        "GMSFree blocked: " + host));
                                return;
                            }
                        }
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook fail InetAddress." + methodName + ": " + t);
        }
    }

    private static boolean isBlockedHost(String host) {
        if (host == null) return false;
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        if (h.isEmpty()) return false;
        for (String suffix : BLOCKED_SUFFIXES) {
            if (h.equals(suffix) || h.endsWith("." + suffix)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------- Firebase
    private static void hookFirebaseMessaging(ClassLoader cl) {
        Class<?> fm = XposedHelpers.findClassIfExists(
                "com.google.firebase.messaging.FirebaseMessaging", cl);
        if (fm == null) return;
        Class<?> tasksClass = XposedHelpers.findClassIfExists(
                "com.google.android.gms.tasks.Tasks", cl);
        if (tasksClass == null) return;

        hookTaskMethod(fm, "getToken", tasksClass, false);
        hookTaskMethod(fm, "deleteToken", tasksClass, false);
        hookTaskMethod(fm, "subscribeToTopic", tasksClass, true);
        hookTaskMethod(fm, "unsubscribeFromTopic", tasksClass, true);
        hookTaskMethod(fm, "send", tasksClass, true);

        hookConstResult(fm, "isAutoInitEnabled", Boolean.FALSE);
        try {
            XposedBridge.hookAllMethods(fm, "setAutoInitEnabled", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(null);
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook fail FirebaseMessaging.setAutoInitEnabled: " + t);
        }
    }

    private static void hookTaskMethod(Class<?> clazz, final String name,
                                       final Class<?> tasksClass, final boolean success) {
        try {
            XposedBridge.hookAllMethods(clazz, name, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!(param.method instanceof Method)) return;
                    Class<?> rt = ((Method) param.method).getReturnType();
                    if (!"com.google.android.gms.tasks.Task".equals(rt.getName())) return;
                    Object task = makeTask(tasksClass, success);
                    if (task != null) {
                        param.setResult(task);
                        logOnce("firebase-stub " + name);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hook fail " + clazz.getName() + "." + name + ": " + t);
        }
    }

    private static Object makeTask(Class<?> tasksClass, boolean success) {
        try {
            String want = success ? "forResult" : "forException";
            for (Method m : tasksClass.getDeclaredMethods()) {
                if (!m.getName().equals(want) || m.getParameterTypes().length != 1) continue;
                m.setAccessible(true);
                if (success) {
                    return m.invoke(null, new Object[]{null});
                }
                return m.invoke(null,
                        new IOException("GMSFree: Google Play services unavailable"));
            }
        } catch (Throwable t) {
            logOnce("makeTask-fail " + t.getClass().getSimpleName());
        }
        return null;
    }

    private static void logOnce(String msg) {
        if (logged.add(msg)) XposedBridge.log(TAG + msg);
    }
}
