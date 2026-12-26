package com.lucian.agentcontainer;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.graphics.drawable.Drawable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** 容器内客人 App 的列举/图标/名称/装入/启动（桌面与 Agent 共用，通用机制）。 */
public final class GuestApps {
    private GuestApps() {}

    // v0.4.9 宿主主进程 ANR 根除：桌面 onResume→refresh 在主线程对每个
    // guest APK 反复 getPackageArchiveInfo 解析大包（knownPackages 一遍、
    // label 一遍、icon 一遍），12 App 测完回桌面直接 ANR。
    // 全部按 文件路径+长度+修改时间 缓存，文件不变零解析。
    private static final java.util.Map<String, PackageInfo> ARCHIVE_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, String> LABEL_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Drawable> ICON_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static String cacheKey(File f) {
        return f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified();
    }

    static PackageInfo archiveInfo(Context ctx, File apk) {
        if (apk == null) return null;
        String key = cacheKey(apk);
        PackageInfo pi = ARCHIVE_CACHE.get(key);
        if (pi != null) return pi;
        pi = ctx.getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), 0);
        if (pi != null) {
            if (ARCHIVE_CACHE.size() > 64) ARCHIVE_CACHE.clear();
            ARCHIVE_CACHE.put(key, pi);
        }
        return pi;
    }

    public static List<String> knownPackages(Context ctx) {
        List<String> pkgs = new ArrayList<>(Engine.installedPackages());
        File guestsDir = new File(ctx.getFilesDir(), "guests");
        File[] kids = guestsDir.listFiles();
        if (kids != null) for (File k : kids) if (k.getName().endsWith(".apk")) {
            PackageInfo pi = archiveInfo(ctx, k);
            if (pi != null && !pkgs.contains(pi.packageName)) pkgs.add(pi.packageName);
        }
        return pkgs;
    }

    public static File apkFileFor(Context ctx, String pkg) {
        File f = new File(ctx.getFilesDir(), "guests/" + pkg + ".apk");
        return f.exists() ? f : null;
    }

    public static String label(Context ctx, String pkg) {
        File apk = apkFileFor(ctx, pkg);
        if (apk != null) {
            String cached = LABEL_CACHE.get(cacheKey(apk));
            if (cached != null) return cached;
        }
        try {
            if (apk != null) {
                PackageInfo pi = archiveInfo(ctx, apk);
                if (pi != null && pi.applicationInfo != null) {
                    pi.applicationInfo.sourceDir = apk.getAbsolutePath();
                    pi.applicationInfo.publicSourceDir = apk.getAbsolutePath();
                    String label = String.valueOf(
                            pi.applicationInfo.loadLabel(ctx.getPackageManager()));
                    LABEL_CACHE.put(cacheKey(apk), label);
                    return label;
                }
            }
            return String.valueOf(ctx.getPackageManager().getApplicationLabel(
                    ctx.getPackageManager().getApplicationInfo(pkg, 0)));
        } catch (Exception e) { return pkg; }
    }

    public static Drawable icon(Context ctx, String pkg) {
        File apk = apkFileFor(ctx, pkg);
        if (apk != null) {
            Drawable cached = ICON_CACHE.get(cacheKey(apk));
            if (cached != null) return cached;
        }
        try {
            if (apk != null) {
                PackageInfo pi = archiveInfo(ctx, apk);
                if (pi != null && pi.applicationInfo != null) {
                    pi.applicationInfo.sourceDir = apk.getAbsolutePath();
                    pi.applicationInfo.publicSourceDir = apk.getAbsolutePath();
                    Drawable icon = pi.applicationInfo.loadIcon(ctx.getPackageManager());
                    if (icon != null) ICON_CACHE.put(cacheKey(apk), icon);
                    return icon;
                }
            }
            return ctx.getPackageManager().getApplicationIcon(pkg);
        } catch (Exception e) { return null; }
    }

    public static String versionSuffix(Context ctx, String pkg) {
        File apk = apkFileFor(ctx, pkg);
        if (apk == null) return "";
        PackageInfo pi = archiveInfo(ctx, apk);
        return pi == null ? "" : " · v" + pi.versionName;
    }

    // ---- v0.4.7 guest 状态标记（桌面角标：装入失败/崩溃/ABI 警告/转译） ----
    // v0.4.9：桌面每个 cell 都调 states() 解码一遍，缓存按 kv 原文比对。
    private static volatile String statesCacheRaw;
    private static volatile java.util.Map<String,
            com.lucian.agentcontainer.harness.GuestState.Entry> statesCache;

    public static java.util.Map<String, com.lucian.agentcontainer.harness.GuestState.Entry> states(Context ctx) {
        String raw = com.lucian.agentcontainer.harness.Store.get(ctx).kv("guest_states", "");
        java.util.Map<String, com.lucian.agentcontainer.harness.GuestState.Entry> cached = statesCache;
        if (cached != null && raw.equals(statesCacheRaw)) return cached;
        java.util.Map<String, com.lucian.agentcontainer.harness.GuestState.Entry> decoded =
                com.lucian.agentcontainer.harness.GuestState.decode(raw);
        statesCacheRaw = raw;
        statesCache = decoded;
        return decoded;
    }

    public static void recordState(Context ctx, String pkg,
                                   com.lucian.agentcontainer.harness.GuestState.State s, String reason) {
        java.util.Map<String, com.lucian.agentcontainer.harness.GuestState.Entry> map = states(ctx);
        com.lucian.agentcontainer.harness.GuestState.put(map, pkg, s, reason, System.currentTimeMillis());
        com.lucian.agentcontainer.harness.Store.get(ctx).kvPut("guest_states",
                com.lucian.agentcontainer.harness.GuestState.encode(map));
        if (s != com.lucian.agentcontainer.harness.GuestState.State.OK) {
            AppLog.log("guest 状态标记 " + pkg + " " + s + "：" + reason);
        }
    }

    /** 装入/克隆结果落状态标记（pkg 已知时）。 */
    public static void recordInstallResult(Context ctx, String pkg, String resultText) {
        if (pkg == null || pkg.isEmpty()) return;
        com.lucian.agentcontainer.harness.GuestState.State s =
                com.lucian.agentcontainer.harness.GuestState.fromInstallResult(resultText);
        recordState(ctx, pkg, s, resultText);
    }

    public static String launch(Context ctx, String pkg) {
        String r = Engine.launch(pkg);
        if (r.startsWith("已启动")) {
            // 启动成功清崩溃/装入失败标记，ABI 警告/转译标记保留
            com.lucian.agentcontainer.harness.GuestState.Entry e = states(ctx).get(pkg);
            if (e != null && (e.state == com.lucian.agentcontainer.harness.GuestState.State.CRASHED
                    || e.state == com.lucian.agentcontainer.harness.GuestState.State.INSTALL_FAILED)) {
                recordState(ctx, pkg, com.lucian.agentcontainer.harness.GuestState.State.OK, "");
            }
            return r;
        }
        if (com.lucian.agentcontainer.harness.GuestState.looksCrashed(r)) {
            recordState(ctx, pkg, com.lucian.agentcontainer.harness.GuestState.State.CRASHED,
                    r + "；归因：" + com.lucian.agentcontainer.harness.CrashClassify.classify(r).describe());
        }
        String launcher = null;
        File apk = apkFileFor(ctx, pkg);
        if (apk != null) {
            Catalog.Result res = Catalog.analyze(ctx, apk);
            for (Catalog.Action a : res.actions) if (a.cls.endsWith("MainActivity")) launcher = a.cls;
            if (launcher == null && !res.actions.isEmpty()) launcher = res.actions.get(0).cls;
        }
        if (launcher == null) {
            android.content.Intent i = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null && i.getComponent() != null) launcher = i.getComponent().getClassName();
        }
        if (launcher == null) return "找不到启动页面：" + pkg;
        return Engine.openActivity(ctx, pkg, launcher);
    }

    /** 保存客人 APK 副本供动作目录静态分析（用户自备/克隆的，不分发第三方 APK）。 */
    public static void saveGuestCopy(Context ctx, File src) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageArchiveInfo(src.getAbsolutePath(), 0);
            if (pi == null) return;
            File dir = new File(ctx.getFilesDir(), "guests");
            dir.mkdirs();
            File dst = new File(dir, pi.packageName + ".apk");
            if (src.getCanonicalPath().equals(dst.getCanonicalPath())) return;
            try (InputStream in = new FileInputStream(src); FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
        } catch (Exception e) { AppLog.log("保存客人副本失败：" + e.getMessage()); }
    }

    public static String installApkFile(Context ctx, File apk) {
        saveGuestCopy(ctx, apk);
        String r = Engine.installApk(apk);
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), 0);
            if (pi != null) recordInstallResult(ctx, pi.packageName, r);
        } catch (Exception ignored) {}
        return r;
    }

    public static String installGuestDemo(Context ctx) {
        try {
            File out = new File(ctx.getCacheDir(), "GuestDemo-v1.apk");
            try (InputStream in = ctx.getAssets().open("GuestDemo-v1.apk");
                 FileOutputStream fos = new FileOutputStream(out)) {
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
            }
            return installApkFile(ctx, out);
        } catch (Exception e) { return "示范客人装入失败：" + e.getMessage(); }
    }

    public static List<ApplicationInfo> cloneCandidates(Context ctx) {
        List<ApplicationInfo> user = new ArrayList<>();
        for (ApplicationInfo a : ctx.getPackageManager().getInstalledApplications(0))
            if ((a.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                    && !a.packageName.equals(ctx.getPackageName())) user.add(a);
        return user;
    }
}
