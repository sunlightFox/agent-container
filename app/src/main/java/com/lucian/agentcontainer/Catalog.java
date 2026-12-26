package com.lucian.agentcontainer;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 静态分析动作目录（宿主内版）：用 PackageManager 解析客人 APK 存档，
 * 列全部 Activity（含未导出）、Service/Receiver/Provider 概览。
 * 深链接的完整 Manifest 解析见 tools/apk_static_analyzer.py（离线版，样本已验证）；
 * 宿主内深链接以手动输入 URI 打开为主，目录中标注导出页面可显式打开。
 */
public final class Catalog {
    public static final class Action {
        public final String title; public final String pkg; public final String cls; public final boolean exported;
        Action(String t, String p, String c, boolean e) { title = t; pkg = p; cls = c; exported = e; }
    }
    public static final class Result {
        public String summary = ""; public final List<Action> actions = new ArrayList<>();
        public final List<String> receivers = new ArrayList<>();
        public final List<String> providers = new ArrayList<>();
        public final List<String> permissions = new ArrayList<>();
        public String packageName = "";
    }
    private Catalog() {}

    public static Result analyze(Context ctx, File apk) {
        Result r = new Result();
        PackageManager pm = ctx.getPackageManager();
        int flags = PackageManager.GET_ACTIVITIES | PackageManager.GET_SERVICES
                | PackageManager.GET_RECEIVERS | PackageManager.GET_PROVIDERS | PackageManager.GET_PERMISSIONS;
        PackageInfo pi = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
        if (pi == null) { r.summary = "无法解析 APK：" + apk.getName(); return r; }
        int act = pi.activities == null ? 0 : pi.activities.length;
        int svc = pi.services == null ? 0 : pi.services.length;
        int rcv = pi.receivers == null ? 0 : pi.receivers.length;
        int prv = pi.providers == null ? 0 : pi.providers.length;
        StringBuilder sb = new StringBuilder();
        sb.append("包名 ").append(pi.packageName)
          .append("\n版本 ").append(pi.versionName).append(" (").append(pi.versionCode).append(")")
          .append("\n页面 ").append(act).append(" · 服务 ").append(svc)
          .append(" · 广播 ").append(rcv).append(" · 数据提供者 ").append(prv);
        r.packageName = pi.packageName;
        if (pi.services != null) for (ServiceInfo s : pi.services) sb.append("\n服务：").append(s.name);
        if (pi.providers != null) for (ProviderInfo p : pi.providers) {
            sb.append("\nProvider：").append(p.authority);
            r.providers.add(p.authority + " (" + p.name + (p.exported ? ",已导出" : ",未导出") + ")");
        }
        if (pi.receivers != null) for (android.content.pm.ActivityInfo a : pi.receivers)
            r.receivers.add(a.name + (a.exported ? "（已导出）" : "（未导出）"));
        if (pi.requestedPermissions != null) for (String perm : pi.requestedPermissions) r.permissions.add(perm);
        r.summary = sb.toString();
        if (pi.activities != null) {
            for (ActivityInfo a : pi.activities) {
                String shortName = a.name.substring(a.name.lastIndexOf('.') + 1);
                r.actions.add(new Action("打开页面：" + shortName + (a.exported ? "（已导出）" : "（未导出）"),
                        pi.packageName, a.name, a.exported));
            }
        }
        return r;
    }

    /** 客人数据目录只读列举（路径/大小），不读文件内容。 */
    public static String listDataDir(Context ctx, String pkg) {
        // 虚拟数据目录布局随引擎版本而定；这里列举宿主私有目录下与包名相关的目录，
        // 集成时按 Bcore 实际布局校准根路径。
        StringBuilder sb = new StringBuilder();
        File base = ctx.getFilesDir().getParentFile();
        List<File> roots = new ArrayList<>();
        if (base != null) {
            roots.add(new File(base, "blackbox/data/user/0/" + pkg));
            roots.add(new File(ctx.getCacheDir().getParentFile(), "blackbox/data/user/0/" + pkg));
            roots.add(new File(base, "data/user/0/" + pkg));
            roots.add(new File(ctx.getFilesDir(), "guests/" + pkg));
        }
        boolean found = false;
        for (File root : roots) {
            if (root.exists()) { found = true; walk(root, root, sb, 0); }
        }
        return found ? sb.toString() : "未找到客人数据目录（可能尚未运行，或引擎布局不同，待真机校准）";
    }

    private static void walk(File root, File f, StringBuilder sb, int depth) {
        if (depth > 3 || sb.length() > 8000) return;
        File[] kids = f.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            String rel = root.toURI().relativize(k.toURI()).getPath();
            sb.append(k.isDirectory() ? "[目录] " : "[文件] ").append(rel);
            if (k.isFile()) sb.append("  ").append(k.length()).append(" B");
            sb.append('\n');
            if (k.isDirectory()) walk(root, k, sb, depth + 1);
        }
    }
}
