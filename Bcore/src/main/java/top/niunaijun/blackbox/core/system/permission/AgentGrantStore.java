package top.niunaijun.blackbox.core.system.permission;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;

import top.niunaijun.blackbox.core.env.BEnvironment;

/**
 * Agent容器 v0.3 引擎改造（在已批准的 NewBlackbox 源码内新增）：
 * 虚拟系统权限授权表。宿主 Agent 的 grant_permission 动作把 "pkg|permission" 写入
 * 虚拟根 system/agent-grants.txt；checkPermission 系列钩子据此对 guest 返回 GRANTED。
 * 注意：这只改变 guest 看到的虚拟权限状态；真实系统能力仍取决于宿主 uid 持有的真实权限。
 */
public final class AgentGrantStore {
    private static Set<String> cache = new HashSet<>();
    private static long cacheMtime = -1;

    private AgentGrantStore() {}

    public static synchronized boolean isGranted(String pkg, String permission) {
        if (pkg == null || permission == null) return false;
        reloadIfChanged();
        return cache.contains(pkg + "|" + permission);
    }

    private static void reloadIfChanged() {
        try {
            File f = new File(BEnvironment.getSystemDir(), "agent-grants.txt");
            long mtime = f.exists() ? f.lastModified() : 0;
            if (mtime == cacheMtime) return;
            cacheMtime = mtime;
            Set<String> next = new HashSet<>();
            if (f.exists()) {
                for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                    String t = line.trim();
                    if (!t.isEmpty()) next.add(t);
                }
            }
            cache = next;
        } catch (Throwable ignored) {
            // 授权表读不到时按未授权处理，不影响引擎其他路径
        }
    }
}
