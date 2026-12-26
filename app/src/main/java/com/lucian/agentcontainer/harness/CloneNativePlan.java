package com.lucian.agentcontainer.harness;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * v0.4.16 已采用（原 v057 预案，物理机证据校准后合入）：克隆引用 / 文件装入的 native 与
 * split 注入计划纯逻辑。Bcore 侧 PackageManagerCompat 按同一 Plan 口径落地（Bcore 不依赖 app 包，逻辑镜像）；
 * GuestApps 克隆日志用 Plan 打警告。
 *
 * 修的现状问题（v0.4.15 代码审查）：
 * 1) primaryCpuAbi 只扫 base APK（AbiUtils.bestAbi(sourceDir)），
 *    split 里的 lib 不计；克隆时宿主 PM 已选好的 primaryCpuAbi 被覆盖。
 * 2) fixJar 把 ai.sharedLibraryFiles 整体替换为 apache legacy jar，
 *    宿主共享库（如 Chrome 的 trichrome）被抹掉。
 * 3) splitSourceDirs/splitPublicSourceDirs/splitNames 从不显式注入，
 *    只靠宿主 ApplicationInfo 拷贝残留；generatePackageInfo 的
 *    pi.splitNames 恒 null。
 * 4) 克隆（FLAG_SYSTEM）跳过 native 解压且 nativeLibraryDir 保留宿主
 *    路径：宿主 extractNativeLibs=false 时该目录为空，loader 只能从
 *    APK zip 直载，前提是 split 路径完整注入；目录不可读时无兜底。
 * 5) secondaryCpuAbi 保留宿主值不校验，与新 primary 位宽可能不一致。
 */
public final class CloneNativePlan {
    private CloneNativePlan() {}

    public static final String APACHE_LEGACY_Q = "/system/framework/org.apache.http.legacy.jar";
    public static final String APACHE_LEGACY = "/system/framework/org.apache.http.legacy.boot.jar";

    public static final class Input {
        public boolean cloneRef;                 // true=克隆引用 FLAG_SYSTEM，false=文件装入
        public String hostPrimaryCpuAbi;         // 宿主 PM 的 primaryCpuAbi（克隆时有，文件装入 null）
        public String hostSecondaryCpuAbi;
        public String hostNativeLibraryDir;      // 宿主 nativeLibraryDir（克隆时有）
        public boolean hostNativeDirReadable;    // 调用方实查：目录存在可读且含 .so
        public List<String> hostSplitDirs = new ArrayList<>();
        public List<String> hostSplitNames = new ArrayList<>();
        public List<String> hostSharedLibraryFiles = new ArrayList<>();
        public Set<String> baseLibAbis = new LinkedHashSet<>();   // base APK lib/<abi>
        public Set<String> splitLibAbis = new LinkedHashSet<>();  // 全部 split 的 lib/<abi> 并集
        public String[] supportedAbis = new String[0];            // Build.SUPPORTED_ABIS
        public boolean hostProcess64 = true;
        public String containerAppLibDir = "";   // BEnvironment.getAppLibDir(pkg)
        public boolean apacheLegacyQExists = true;
    }

    public static final class Plan {
        public String primaryCpuAbi;
        public String secondaryCpuAbi;           // null=清除
        public String nativeLibraryDir;
        public boolean extractNativeLibs;        // 是否需把 base+split 的 .so 解压到容器 lib 目录
        public List<String> splitSourceDirs = new ArrayList<>();
        public List<String> splitNames = new ArrayList<>();
        public List<String> sharedLibraryFiles = new ArrayList<>();
        public List<String> warnings = new ArrayList<>();
    }

    static boolean is64(String abi) {
        return "arm64-v8a".equals(abi) || "x86_64".equals(abi);
    }

    /** 宿主 ABI 偏好序（与 AbiLogic.hostPreference 同口径，含转译补位）。 */
    static List<String> hostPreference(String[] supportedAbis) {
        List<String> pref = new ArrayList<>();
        if (supportedAbis != null) for (String a : supportedAbis) {
            if (a != null && !pref.contains(a)) pref.add(a);
        }
        if (pref.contains("x86_64") && !pref.contains("arm64-v8a")) pref.add("arm64-v8a");
        if (pref.contains("x86")) {
            if (!pref.contains("armeabi-v7a")) pref.add("armeabi-v7a");
            if (!pref.contains("armeabi")) pref.add("armeabi");
        }
        return pref;
    }

    public static Plan plan(Input in) {
        Plan p = new Plan();
        Set<String> guestAbis = new LinkedHashSet<>(in.baseLibAbis);
        guestAbis.addAll(in.splitLibAbis);
        List<String> pref = hostPreference(in.supportedAbis);

        // ---- primaryCpuAbi ----
        // 克隆：宿主 PM 已按设备选好 ABI 且 guest 确有该 ABI 库（或库在
        // 共享库里、base+split 都扫不到）时保留宿主值，不被 base-only
        // 扫描覆盖。其余情况按偏好序在 base∪split 里选同位宽最佳。
        String primary = null;
        if (in.cloneRef && in.hostPrimaryCpuAbi != null
                && is64(in.hostPrimaryCpuAbi) == in.hostProcess64
                && (guestAbis.contains(in.hostPrimaryCpuAbi) || guestAbis.isEmpty())) {
            primary = in.hostPrimaryCpuAbi;
            if (guestAbis.isEmpty()) {
                p.warnings.add("base+split 均无 lib/<abi>：native 库可能在共享库"
                        + "（如 trichrome）或 split 未扫全，保留宿主 primaryCpuAbi="
                        + primary + " 并须保留 sharedLibraryFiles");
            }
        } else {
            for (String abi : pref) {
                if (guestAbis.contains(abi) && is64(abi) == in.hostProcess64) {
                    primary = abi;
                    break;
                }
            }
            if (primary == null && !guestAbis.isEmpty()) {
                // 只有异位宽库：如实标注，primary 仍给 guest 唯一 ABI 供归因
                primary = guestAbis.iterator().next();
                p.warnings.add("guest 只有异位宽库 " + guestAbis
                        + "，native 无法加载（位宽不匹配）");
            }
            if (primary == null) {
                primary = pref.isEmpty() ? null : pref.get(0);
            }
        }
        p.primaryCpuAbi = primary;

        // ---- secondaryCpuAbi：与 primary 同位宽且 guest 有库才保留 ----
        if (in.hostSecondaryCpuAbi != null
                && !in.hostSecondaryCpuAbi.equals(primary)
                && is64(in.hostSecondaryCpuAbi) == in.hostProcess64
                && guestAbis.contains(in.hostSecondaryCpuAbi)) {
            p.secondaryCpuAbi = in.hostSecondaryCpuAbi;
        } else {
            p.secondaryCpuAbi = null;
        }

        // ---- split 注入：克隆显式注入宿主 split；文件装入单 APK 无 split ----
        if (in.cloneRef) {
            p.splitSourceDirs.addAll(in.hostSplitDirs);
            p.splitNames.addAll(in.hostSplitNames);
            if (p.splitNames.size() != p.splitSourceDirs.size()) {
                p.warnings.add("splitNames 与 splitSourceDirs 数量不一致（"
                        + p.splitNames.size() + " vs " + p.splitSourceDirs.size()
                        + "），注入前须以宿主 PackageInfo 为准对齐");
            }
        } else if (!in.hostSplitDirs.isEmpty()) {
            p.warnings.add("文件装入只有 base APK，宿主 split " + in.hostSplitDirs.size()
                    + " 个未装入，split 内组件/资源/native 库将缺失");
        }

        // ---- sharedLibraryFiles：保留宿主共享库，apache legacy 只补不换 ----
        for (String s : in.hostSharedLibraryFiles) {
            if (s != null && !p.sharedLibraryFiles.contains(s)) p.sharedLibraryFiles.add(s);
        }
        String apache = in.apacheLegacyQExists ? APACHE_LEGACY_Q : APACHE_LEGACY;
        if (!p.sharedLibraryFiles.contains(apache)
                && !p.sharedLibraryFiles.contains(APACHE_LEGACY)
                && !p.sharedLibraryFiles.contains(APACHE_LEGACY_Q)) {
            p.sharedLibraryFiles.add(apache);
        }

        // ---- nativeLibraryDir / 解压 ----
        // 文件装入：恒容器 lib 目录 + 解压（现状行为，保留）。
        // 克隆：宿主目录可读且有库 → 保留宿主目录不解压；
        //       宿主目录为空/不可读（extractNativeLibs=false 常见）→
        //       仍可从 APK zip 直载（前提 split 已注入），但为隔离
        //       SELinux/路径重定向变量，预案默认解压到容器 lib 目录
        //       并指向它；直载只作解压失败时的降级并打警告。
        if (!in.cloneRef) {
            p.nativeLibraryDir = in.containerAppLibDir;
            p.extractNativeLibs = !guestAbis.isEmpty();
        } else if (in.hostNativeLibraryDir != null && !in.hostNativeLibraryDir.isEmpty()
                && in.hostNativeDirReadable) {
            p.nativeLibraryDir = in.hostNativeLibraryDir;
            p.extractNativeLibs = false;
        } else {
            p.nativeLibraryDir = in.containerAppLibDir;
            p.extractNativeLibs = !guestAbis.isEmpty();
            p.warnings.add("克隆宿主 nativeLibraryDir 为空/不可读（"
                    + in.hostNativeLibraryDir + "）：解压 base+split 的 "
                    + primary + " 库到容器 lib 目录，不依赖 APK zip 直载");
            if (guestAbis.isEmpty()) {
                p.warnings.add("且 base+split 无库可解压：native 只能来自共享库，"
                        + "sharedLibraryFiles 必须完整保留，否则 lib 加载/SIGSEGV");
            }
        }
        return p;
    }
}
