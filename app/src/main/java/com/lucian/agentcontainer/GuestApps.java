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
        syncCloneRefs(ctx);
        List<String> pkgs = new ArrayList<>(Engine.installedPackages());
        for (String pkg : cloneRefs(ctx).keySet())
            if (!pkgs.contains(pkg)) pkgs.add(pkg);
        File guestsDir = new File(ctx.getFilesDir(), "guests");
        File[] kids = guestsDir.listFiles();
        if (kids != null) for (File k : kids) if (k.getName().endsWith(".apk")) {
            PackageInfo pi = archiveInfo(ctx, k);
            if (pi != null && !pkgs.contains(pi.packageName)) pkgs.add(pi.packageName);
        }
        return pkgs;
    }

    /**
     * 静态分析/label/icon 用的 APK 路径。克隆引用模式直接返回宿主
     * sourceDir（只读静态读，不保存副本）；文件装入返回本地副本。
     * 宿主已卸载时返回 null（失效标注见 syncCloneRefs）。
     */
    public static File apkFileFor(Context ctx, String pkg) {
        com.lucian.agentcontainer.harness.CloneRef.Ref ref = cloneRefs(ctx).get(pkg);
        if (ref != null && ref.isReference()) {
            File host = new File(ref.sourceDir);
            return host.exists() ? host : null;
        }
        File f = new File(ctx.getFilesDir(), "guests/" + pkg + ".apk");
        return f.exists() ? f : null;
    }

    public static boolean isCloneRef(Context ctx, String pkg) {
        com.lucian.agentcontainer.harness.CloneRef.Ref ref = cloneRefs(ctx).get(pkg);
        return ref != null && ref.isReference();
    }

    // ---- v0.4.11 克隆引用真机包（不复制，独立数据） ----
    private static volatile String cloneCacheRaw;
    private static volatile java.util.Map<String,
            com.lucian.agentcontainer.harness.CloneRef.Ref> cloneCache;

    public static java.util.Map<String, com.lucian.agentcontainer.harness.CloneRef.Ref>
            cloneRefs(Context ctx) {
        String raw = com.lucian.agentcontainer.harness.Store.get(ctx).kv("clone_refs", "");
        java.util.Map<String, com.lucian.agentcontainer.harness.CloneRef.Ref> cached = cloneCache;
        if (cached != null && raw.equals(cloneCacheRaw)) return cached;
        java.util.Map<String, com.lucian.agentcontainer.harness.CloneRef.Ref> decoded =
                com.lucian.agentcontainer.harness.CloneRef.decode(raw);
        cloneCacheRaw = raw;
        cloneCache = decoded;
        return decoded;
    }

    private static void saveCloneRefs(Context ctx,
            java.util.Map<String, com.lucian.agentcontainer.harness.CloneRef.Ref> map) {
        String raw = com.lucian.agentcontainer.harness.CloneRef.encode(map);
        com.lucian.agentcontainer.harness.Store.get(ctx).kvPut("clone_refs", raw);
        cloneCacheRaw = raw;
        cloneCache = map;
    }

    /**
     * 克隆已装应用：引用宿主 sourceDir/splitSourceDirs，不复制 APK；
     * split 不能全引用时回退复制装入并标注。旧版遗留的 guests 副本
     * 在引用模式下删除（无副本证据）。数据目录独立，不动宿主数据。
     */
    public static String installCloneRef(Context ctx, ApplicationInfo a) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(a.packageName, 0);
            List<String> splits = new ArrayList<>();
            List<Boolean> readable = new ArrayList<>();
            if (a.splitSourceDirs != null) for (String sp : a.splitSourceDirs) {
                splits.add(sp);
                File f = new File(sp);
                readable.add(f.exists() && f.canRead());
            }
            long vc = pi.getLongVersionCode();
            // v0.4.16 base 不可读直接中文拒绝，不进引擎报误导文案
            File baseFile = a.sourceDir == null ? null : new File(a.sourceDir);
            if (baseFile == null || !baseFile.exists() || !baseFile.canRead()) {
                String r = "克隆失败：" + a.packageName + " 宿主包文件不可读（"
                        + a.sourceDir + "），无法引用克隆；确认 App 未被禁用/卸载后重试";
                recordInstallResult(ctx, a.packageName, r);
                AppLog.log("克隆 " + a.packageName + " -> " + r);
                return r;
            }
            com.lucian.agentcontainer.harness.CloneRef.Ref ref =
                    com.lucian.agentcontainer.harness.CloneRef.decide(
                            a.packageName, a.sourceDir, splits, readable,
                            vc, pi.lastUpdateTime);
            // v0.4.16 P0：引擎成功后才落引用记录/删旧副本；失败回滚，
            // 不再残留「已在容器」预勾排除导致勾了报未勾选且无法重试。
            String r;
            boolean ok;
            if (ref.isReference()) {
                r = Engine.installClone(a.packageName);
                ok = r.startsWith("克隆完成");
                boolean removed = false;
                if (ok) {
                    File oldCopy = new File(ctx.getFilesDir(), "guests/" + a.packageName + ".apk");
                    removed = oldCopy.exists() && oldCopy.delete();
                }
                int shared = a.sharedLibraryFiles == null ? 0 : a.sharedLibraryFiles.length;
                r += "；克隆方式：引用宿主包不复制（sourceDir=" + a.sourceDir
                        + (splits.isEmpty() ? "" : "，split 引用 " + splits.size() + " 个")
                        + "，共享库 " + shared + " 个，nativeLibraryDir=" + a.nativeLibraryDir
                        + "）；数据独立于宿主"
                        + (ok ? (removed ? "；已删除旧版 APK 副本" : "；容器内无 APK 副本")
                              : "；装入失败未记录引用，可重新勾选重试");
            } else {
                r = installApkFile(ctx, new File(a.sourceDir));
                ok = r.startsWith("装入完成");
                r += "；克隆方式：回退复制（" + ref.note + "）"
                        + (ok ? "" : "；装入失败未记录引用，可重新勾选重试");
            }
            if (ok) {
                java.util.Map<String, com.lucian.agentcontainer.harness.CloneRef.Ref> map =
                        new java.util.LinkedHashMap<>(cloneRefs(ctx));
                map.put(a.packageName, ref);
                saveCloneRefs(ctx, map);
            }
            recordInstallResult(ctx, a.packageName, r);
            AppLog.log("克隆 " + com.lucian.agentcontainer.harness.CloneRef.describe(ref)
                    + " -> " + r);
            return r;
        } catch (Exception e) {
            return "克隆失败：" + e.getMessage();
        }
    }

    /**
     * 宿主更新同步 / 卸载标注：引用模式逐个核对宿主现状。
     * 更新→刷新引用重装（数据目录不动）；卸载/路径消失→HOST_GONE 角标。
     * 只做 PM 查询与必要的重装，knownPackages/launch 前调用。
     */
    public static void syncCloneRefs(Context ctx) {
        java.util.Map<String, com.lucian.agentcontainer.harness.CloneRef.Ref> map = cloneRefs(ctx);
        if (map.isEmpty()) return;
        boolean changed = false;
        java.util.Map<String, com.lucian.agentcontainer.harness.CloneRef.Ref> next =
                new java.util.LinkedHashMap<>(map);
        for (com.lucian.agentcontainer.harness.CloneRef.Ref ref : map.values()) {
            if (!ref.isReference()) continue;
            PackageInfo pi = null;
            try { pi = ctx.getPackageManager().getPackageInfo(ref.pkg, 0); }
            catch (Exception ignored) {}
            boolean installed = pi != null && pi.applicationInfo != null;
            String hostSrc = installed ? pi.applicationInfo.sourceDir : null;
            com.lucian.agentcontainer.harness.CloneRef.HostState hs =
                    com.lucian.agentcontainer.harness.CloneRef.hostState(ref, installed,
                            hostSrc, installed ? pi.getLongVersionCode() : 0,
                            installed ? pi.lastUpdateTime : 0,
                            hostSrc != null && new File(hostSrc).exists());
            if (hs == com.lucian.agentcontainer.harness.CloneRef.HostState.HOST_GONE) {
                com.lucian.agentcontainer.harness.GuestState.Entry e = states(ctx).get(ref.pkg);
                if (e == null || e.state != com.lucian.agentcontainer.harness.GuestState.State.HOST_GONE) {
                    recordState(ctx, ref.pkg,
                            com.lucian.agentcontainer.harness.GuestState.State.HOST_GONE,
                            "宿主 App 已卸载或路径消失，克隆引用失效；容器内数据保留，"
                                    + "重装宿主 App 后重新克隆或从容器卸载");
                    AppLog.log("克隆引用失效（宿主已卸载）：" + ref.pkg);
                }
            } else if (hs == com.lucian.agentcontainer.harness.CloneRef.HostState.UPDATED) {
                AppLog.log("宿主已更新，同步克隆引用：" + ref.pkg
                        + " versionCode " + ref.versionCode + " -> " + pi.getLongVersionCode());
                String r = Engine.installClone(ref.pkg);
                List<String> splits = new ArrayList<>();
                List<Boolean> readable = new ArrayList<>();
                if (pi.applicationInfo.splitSourceDirs != null)
                    for (String sp : pi.applicationInfo.splitSourceDirs) {
                        splits.add(sp);
                        File f = new File(sp);
                        readable.add(f.exists() && f.canRead());
                    }
                com.lucian.agentcontainer.harness.CloneRef.Ref fresh =
                        com.lucian.agentcontainer.harness.CloneRef.decide(ref.pkg, hostSrc,
                                splits, readable, pi.getLongVersionCode(), pi.lastUpdateTime);
                fresh.note = "宿主更新已同步（" + r + "）；" + fresh.note;
                // v0.4.16 重装失败不保存 fresh，下次继续重试同步
                if (r.startsWith("克隆完成")) {
                    next.put(ref.pkg, fresh);
                    changed = true;
                } else {
                    AppLog.log("宿主更新同步失败保留旧引用待重试：" + ref.pkg + " -> " + r);
                }
                recordInstallResult(ctx, ref.pkg, r);
            } else {
                com.lucian.agentcontainer.harness.GuestState.Entry e = states(ctx).get(ref.pkg);
                if (e != null && e.state == com.lucian.agentcontainer.harness.GuestState.State.HOST_GONE) {
                    recordState(ctx, ref.pkg,
                            com.lucian.agentcontainer.harness.GuestState.State.OK, "");
                }
            }
        }
        if (changed) saveCloneRefs(ctx, next);
    }

    /** 容器卸载时清本地痕迹：只删 guests 副本与引用记录，绝不删宿主包。 */
    public static void removeGuestLocal(Context ctx, String pkg) {
        File copy = new File(ctx.getFilesDir(), "guests/" + pkg + ".apk");
        if (copy.exists()) copy.delete();
        java.util.Map<String, com.lucian.agentcontainer.harness.CloneRef.Ref> map =
                new java.util.LinkedHashMap<>(cloneRefs(ctx));
        if (map.remove(pkg) != null) saveCloneRefs(ctx, map);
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
        syncCloneRefs(ctx);
        com.lucian.agentcontainer.harness.GuestState.Entry gone = states(ctx).get(pkg);
        if (gone != null && gone.state
                == com.lucian.agentcontainer.harness.GuestState.State.HOST_GONE) {
            return "启动失败：宿主 App 已卸载，克隆引用失效（" + pkg
                    + "）；重装宿主 App 后重新克隆，或从容器卸载";
        }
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
        // v0.4.17：引擎成功后才存副本，失败不留孤儿副本冒充已在容器
        String r = Engine.installApk(apk);
        if (r.startsWith("装入完成")) saveGuestCopy(ctx, apk);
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

    /** 已在容器内的包（文件装入 + 克隆引用），克隆对话框标注/预勾用。 */
    public static java.util.Set<String> inContainerPackages(Context ctx) {
        return new java.util.HashSet<>(knownPackages(ctx));
    }

    /** v0.4.16 已在容器但上次装入失败/宿主曾消失：允许勾选重试克隆，
     * 不再被预勾排除报「未勾选新应用」。 */
    public static boolean cloneRetryable(Context ctx, String pkg) {
        com.lucian.agentcontainer.harness.GuestState.Entry e = states(ctx).get(pkg);
        return e != null && (e.install
                == com.lucian.agentcontainer.harness.GuestState.State.INSTALL_FAILED
                || e.install == com.lucian.agentcontainer.harness.GuestState.State.HOST_GONE
                || e.state == com.lucian.agentcontainer.harness.GuestState.State.INSTALL_FAILED
                || e.state == com.lucian.agentcontainer.harness.GuestState.State.HOST_GONE);
    }

    /** 宿主已装包名（无 Chrome 三态判定用）。 */
    public static List<String> hostPackages(Context ctx) {
        List<String> out = new ArrayList<>();
        try {
            for (ApplicationInfo a : ctx.getPackageManager().getInstalledApplications(0))
                out.add(a.packageName);
        } catch (Throwable ignored) {}
        return out;
    }

    /** APK 签名证书 SHA-256 指纹（archive 或宿主已装包），无则空串。 */
    public static String signerSha256Archive(Context ctx, File apk) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageArchiveInfo(
                    apk.getAbsolutePath(),
                    android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES);
            return signerSha256(pi);
        } catch (Throwable e) { return ""; }
    }

    public static String signerSha256Host(Context ctx, String pkg) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(pkg,
                    android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES);
            return signerSha256(pi);
        } catch (Throwable e) { return ""; }
    }

    private static String signerSha256(PackageInfo pi) {
        try {
            if (pi == null || pi.signingInfo == null) return "";
            android.content.pm.Signature[] sigs = pi.signingInfo.hasMultipleSigners()
                    ? pi.signingInfo.getApkContentsSigners()
                    : pi.signingInfo.getSigningCertificateHistory();
            if (sigs == null || sigs.length == 0) return "";
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(sigs[0].toByteArray());
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable e) { return ""; }
    }

    public static String fileSha256(File f) {
        try (InputStream in = new FileInputStream(f)) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable e) { return ""; }
    }

    public static List<ApplicationInfo> cloneCandidates(Context ctx) {
        // v0.4.12 物理机实测 bug：Chrome 在模拟器/许多真机是系统应用
        // (FLAG_SYSTEM|UPDATED_SYSTEM_APP)，旧版只列第三方应用导致
        // Chrome 根本无法勾选克隆。现纳入有桌面入口(MAIN/LAUNCHER)的
        // 系统应用；无入口的系统组件仍不列，避免列表被系统服务淹没。
        android.content.pm.PackageManager pm = ctx.getPackageManager();
        java.util.Set<String> launchable = new java.util.HashSet<>();
        android.content.Intent main = new android.content.Intent(
                android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_LAUNCHER);
        for (android.content.pm.ResolveInfo ri : pm.queryIntentActivities(main,
                    android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS))
            if (ri.activityInfo != null) launchable.add(ri.activityInfo.packageName);
        List<ApplicationInfo> user = new ArrayList<>();
        for (ApplicationInfo a : pm.getInstalledApplications(
                    android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS
                            | android.content.pm.PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS)) {
            if (a.packageName.equals(ctx.getPackageName())) continue;
            boolean system = (a.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            if (com.lucian.agentcontainer.harness.CloneRef.isCloneCandidate(
                    system, launchable.contains(a.packageName))) user.add(a);
        }
        // label 预计算一次再排序（旧版比较器逐次 loadLabel O(n log n) 次资源加载）
        java.util.Map<String, String> labels = new java.util.HashMap<>();
        for (ApplicationInfo a : user) {
            try { labels.put(a.packageName, String.valueOf(a.loadLabel(pm))); }
            catch (Throwable e) { labels.put(a.packageName, a.packageName); }
        }
        user.sort((x, y) -> labels.getOrDefault(x.packageName, x.packageName)
                .compareToIgnoreCase(labels.getOrDefault(y.packageName, y.packageName)));
        return user;
    }
}
