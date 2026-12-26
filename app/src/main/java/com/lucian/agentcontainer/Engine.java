package com.lucian.agentcontainer;

import android.content.Context;
import android.content.Intent;
import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 虚拟化引擎适配层（反射调用，避免宿主壳与引擎类强耦合）。
 * 目标引擎：ALEX5402/NewBlackbox（Apache-2.0），API 已按 Bcore 源码校准：installPackageAsUser(File|String,int)、uninstallPackageAsUser、
 * clearPackage、stopPackage、getInstalledPackages(flags,int)、launchApk、startActivity(Intent,int)。
 * 引擎缺失时所有操作返回明确失败，绝不假装成功。
 */
public final class Engine {
    public static final int USER_ID = 0;
    private static Object core;
    private static String coreClassName;

    private Engine() {}

    public static synchronized boolean available() {
        if (core != null) return true;
        String[] candidates = {
            "top.niunaijun.blackbox.BlackBoxCore",
            "top.niunaijun.blackbox.core.BlackBoxCore",
            "com.blackbox.BlackBoxCore"
        };
        for (String name : candidates) {
            try {
                Class<?> cls = Class.forName(name);
                Method get = cls.getMethod("get");
                core = get.invoke(null);
                if (core != null) { coreClassName = name; AppLog.log("引擎已就绪：" + name); return true; }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    public static String status() {
        return available() ? "引擎已就绪（" + coreClassName + "）"
                           : "引擎未集成：当前构建不含虚拟化引擎，装入/启动不可用";
    }

    private static Object call(String method, Class<?>[] sig, Object... args) throws Exception {
        if (!available()) throw new IllegalStateException("引擎未集成");
        Method m = core.getClass().getMethod(method, sig);
        return m.invoke(core, args);
    }

    public static String installApk(File apk) {
        try {
            Object r = call("installPackageAsUser", new Class<?>[]{File.class, int.class}, apk, USER_ID);
            String err = installError(r);
            String warn = installWarning(r);
            AppLog.log("装入 APK " + apk.getName() + " -> " + (err == null ? "success" : err)
                    + (warn.isEmpty() ? "" : " 警告：" + warn));
            if (err != null) return "装入失败：" + err;
            return "装入完成：" + apk.getName() + (warn.isEmpty() ? "" : "（ABI 警告 " + warn + "）");
        } catch (Exception e) {
            AppLog.log("装入失败 " + apk.getName() + "：" + rootMsg(e));
            return "装入失败：" + rootMsg(e);
        }
    }

    public static String installClone(String pkg) {
        try {
            Object r = call("installPackageAsUser", new Class<?>[]{String.class, int.class}, pkg, USER_ID);
            String err = installError(r);
            String warn = installWarning(r);
            AppLog.log("克隆已装 App " + pkg + " -> " + (err == null ? "success" : err)
                    + (warn.isEmpty() ? "" : " 警告：" + warn));
            if (err != null) return "克隆失败：" + err;
            return "克隆完成：" + pkg + (warn.isEmpty() ? "" : "（ABI 警告 " + warn + "）");
        } catch (Exception e) {
            AppLog.log("克隆失败 " + pkg + "：" + rootMsg(e));
            return "克隆失败：" + rootMsg(e);
        }
    }

    /** 成功但带 ABI 警告（转译/位宽不匹配）时 InstallResult.msg 非空，带回宿主打标记。 */
    private static String installWarning(Object r) {
        if (r == null) return "";
        try {
            boolean ok = r.getClass().getField("success").getBoolean(r);
            if (!ok) return "";
            Object msg = r.getClass().getField("msg").get(r);
            return msg == null ? "" : msg.toString();
        } catch (Throwable ignored) { return ""; }
    }

    public static String uninstall(String pkg) {
        try {
            call("uninstallPackageAsUser", new Class<?>[]{String.class, int.class}, pkg, USER_ID);
            AppLog.log("已卸载客人 " + pkg);
            return "已卸载：" + pkg;
        } catch (Exception e) { return "卸载失败：" + rootMsg(e); }
    }

    public static String clearData(String pkg) {
        try {
            call("clearPackage", new Class<?>[]{String.class, int.class}, pkg, USER_ID);
            AppLog.log("已清除客人数据 " + pkg);
            return "已清除数据：" + pkg;
        } catch (Exception e) { return "清除失败：" + rootMsg(e); }
    }

    public static String stop(String pkg) {
        try {
            call("stopPackage", new Class<?>[]{String.class, int.class}, pkg, USER_ID);
            AppLog.log("已停止客人 " + pkg);
            return "已停止：" + pkg;
        } catch (Exception e) { return "停止失败：" + rootMsg(e); }
    }

    /** 容器内已装客人包名列表；引擎不可用时返回空表。 */
    public static List<String> installedPackages() {
        List<String> out = new ArrayList<>();
        try {
            Object r = call("getInstalledPackages", new Class<?>[]{int.class, int.class}, 0, USER_ID);
            if (r instanceof List) {
                for (Object item : (List<?>) r) {
                    String pkg = extractPackage(item);
                    if (pkg != null) out.add(pkg);
                }
            }
        } catch (Exception e) {
            AppLog.log("读取容器列表失败：" + rootMsg(e));
        }
        return out;
    }

    private static String extractPackage(Object item) {
        if (item == null) return null;
        if (item instanceof String) return (String) item;
        for (String m : new String[]{"getPackageName", "packageName"}) {
            try { Object v = item.getClass().getMethod(m).invoke(item); if (v != null) return v.toString(); }
            catch (Throwable ignored) {}
        }
        for (String f : new String[]{"packageName", "pkg"}) {
            try { Object v = item.getClass().getField(f).get(item); if (v != null) return v.toString(); }
            catch (Throwable ignored) {}
        }
        return null;
    }

    /**
     * 在容器内打开客人页面：显式 Intent（组件名）或深链接 URI。
     * 虚拟 AMS 会拦截并在 stub 进程内拉起客人 Activity（未导出页面可达性待真机验证）。
     */
    public static String openActivity(Context ctx, String pkg, String activityClass) {
        try {
            Intent i = new Intent();
            i.setClassName(pkg, activityClass);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            call("startActivity", new Class<?>[]{Intent.class, int.class}, i, USER_ID);
            AppLog.log("打开页面 " + pkg + "/" + activityClass);
            return "已发送打开页面指令：" + activityClass;
        } catch (Exception e) {
            AppLog.log("打开页面失败 " + activityClass + "：" + rootMsg(e));
            return "打开失败：" + rootMsg(e);
        }
    }

    public static String openDeepLink(Context ctx, String uri) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            call("startActivity", new Class<?>[]{Intent.class, int.class}, i, USER_ID);
            AppLog.log("打开深链接 " + uri);
            return "已发送深链接：" + uri;
        } catch (Exception e) { return "深链接打开失败：" + rootMsg(e); }
    }

    /** InstallResult.success/msg 校验（Bcore 源码字段）；成功返回 null。 */
    private static String installError(Object r) {
        if (r == null) return "引擎无返回";
        try {
            boolean ok = r.getClass().getField("success").getBoolean(r);
            if (ok) return null;
            Object msg = r.getClass().getField("msg").get(r);
            return msg == null ? "未知错误" : msg.toString();
        } catch (Throwable t) {
            // v0.4.16 反射校验失败不再假成功
            return "引擎结果校验失败：" + t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }

    /** 在指定 guest 内打开深链接（v0.4.11 Chrome open_url：VIEW 限定包名，
     *  不被其他 guest/宿主浏览器抢走）。 */
    public static String openDeepLinkIn(Context ctx, String pkg, String uri) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri));
            if (pkg != null && !pkg.isEmpty()) i.setPackage(pkg);
            // Chrome 家族带官方 skip FRE extra：欢迎页 spinner 在 guest 内
            // 等 policy/child 回调可能永不返回；跳过 FRE 不登录不同步。
            if (com.lucian.agentcontainer.harness.BrowserSkill.isChromeFamily(pkg)) {
                i.putExtra(com.lucian.agentcontainer.harness.BrowserSkill.SKIP_FRE_EXTRA, true);
                // 显式 Main 入口：隐式 VIEW 在 guest PM 可能直达 FirstRunActivity
                // 绕过 ChromeTabbedActivity 的 FRE 检查（含 skip extra 判定）。
                i.setClassName(pkg, "com.google.android.apps.chrome.Main");
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            call("startActivity", new Class<?>[]{Intent.class, int.class}, i, USER_ID);
            AppLog.log("打开深链接 " + uri + " in " + pkg);
            return "已发送深链接：" + uri + "（" + pkg + "）";
        } catch (Exception e) { return "深链接打开失败：" + rootMsg(e); }
    }

    public static String launch(String pkg) {
        try {
            Object r = call("launchApk", new Class<?>[]{String.class, int.class}, pkg, USER_ID);
            boolean ok = Boolean.TRUE.equals(r);
            AppLog.log("启动客人 " + pkg + " -> " + ok);
            return ok ? "已启动：" + pkg : "启动失败（无启动页面或引擎拒绝）：" + pkg;
        } catch (Exception e) { return "启动失败：" + rootMsg(e); }
    }

    static String rootMsg(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) t = t.getCause();
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }
}
