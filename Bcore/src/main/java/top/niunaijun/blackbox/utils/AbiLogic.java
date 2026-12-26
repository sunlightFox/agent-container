package top.niunaijun.blackbox.utils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * ABI 判定纯逻辑（无 Android 依赖，JVM 可测，v0.4.7）。
 *
 * 背景（v0.4.6 物理机 x86_64 模拟器复测）：旧 AbiUtils 只认 ARM 三目录，
 * 且用宿主进程位宽一刀切——armeabi-v7a-only 的 4 个 App 在 64 位宿主上
 * 直接被拒装；x86/x86_64 库不识别（靠「无库」误判放行）；缓存以 File
 * 路径为键永不失效，同路径 APK 被替换后仍用旧判定。
 * 本类负责：解析 APK 内 lib/<abi>/ 目录、按宿主 ABI 偏好选最佳 guest ABI、
 * 给出支持结论与中文原因（原生/转译/位宽不匹配可尝试/不支持）。
 */
public final class AbiLogic {
    private AbiLogic() {}

    public static final String[] KNOWN_ABIS =
            {"arm64-v8a", "armeabi-v7a", "armeabi", "x86_64", "x86"};

    public enum Verdict {
        /** 无 native 库，纯 Java/Kotlin，任何宿主可装。 */
        NO_NATIVE,
        /** guest 有与宿主同架构同位宽的库，原生加载。 */
        NATIVE,
        /** guest 库与宿主同位宽不同架构（如 arm64 库在 x86_64 模拟器），靠系统转译层。 */
        TRANSLATED,
        /** guest 只有与宿主进程位宽不同的库（如 armeabi-v7a-only 在 64 位宿主）：
         *  允许装入尝试，native 库无法加载，App 若强依赖 native 会崩/功能缺失。 */
        BITNESS_MISMATCH,
        /** guest 库架构宿主完全无法处理。 */
        UNSUPPORTED
    }

    public static final class Result {
        public final Verdict verdict;
        public final String bestAbi;      // 选定的 guest ABI，无库时为 null
        public final Set<String> guestAbis;
        public final String reason;       // 中文原因，装入结果/日志/桌面标记共用

        Result(Verdict v, String best, Set<String> guest, String reason) {
            this.verdict = v; this.bestAbi = best; this.guestAbis = guest; this.reason = reason;
        }

        /** 是否允许装入（位宽不匹配也放行尝试，但 reason 必须如实标注）。 */
        public boolean installable() { return verdict != Verdict.UNSUPPORTED; }
    }

    public static boolean is64(String abi) {
        return "arm64-v8a".equals(abi) || "x86_64".equals(abi);
    }

    public static boolean isArm(String abi) {
        return abi != null && abi.startsWith("arm");
    }

    /** 从 APK 条目名解析 lib/<abi>/*.so 的 ABI 集合（精确分段，armeabi-v7a 不再被 armeabi 吞）。 */
    public static Set<String> parseLibAbis(Iterable<String> entryNames) {
        Set<String> out = new LinkedHashSet<>();
        if (entryNames == null) return out;
        for (String name : entryNames) {
            if (name == null || !name.startsWith("lib/") || !name.endsWith(".so")) continue;
            String rest = name.substring(4);
            int slash = rest.indexOf('/');
            if (slash <= 0) continue;
            String abi = rest.substring(0, slash);
            for (String k : KNOWN_ABIS) if (k.equals(abi)) { out.add(abi); break; }
        }
        return out;
    }

    /**
     * 宿主 ABI 偏好序：宿主 SUPPORTED_ABIS 原序在前；
     * x86_64 宿主补 arm64-v8a（ndk_translation）、x86 宿主补 armeabi-v7a/armeabi；
     * ARM 宿主不补 x86（真机无 x86 转译层）。
     */
    public static List<String> hostPreference(String[] supportedAbis) {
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

    /**
     * 判定 guest 在宿主上能否装入/以何种方式跑 native 库。
     * @param guestAbis APK 内 native 库 ABI 集合
     * @param supportedAbis 宿主 Build.SUPPORTED_ABIS
     * @param hostProcess64 宿主进程是否 64 位（guest 与 stub 同进程位宽）
     */
    public static Result evaluate(Set<String> guestAbis, String[] supportedAbis, boolean hostProcess64) {
        Set<String> guest = guestAbis == null ? new LinkedHashSet<>() : guestAbis;
        if (guest.isEmpty()) {
            return new Result(Verdict.NO_NATIVE, null, guest, "无 native 库，纯托管代码可装入");
        }
        List<String> pref = hostPreference(supportedAbis);
        String primary = pref.isEmpty() ? null : pref.get(0);
        // 1) 偏好序内同位宽命中：原生或转译
        for (String abi : pref) {
            if (!guest.contains(abi)) continue;
            if (is64(abi) != hostProcess64) continue;
            if (abi.equals(primary)) {
                return new Result(Verdict.NATIVE, abi, guest,
                        "guest 含 " + abi + " 库，与宿主同架构原生加载");
            }
            return new Result(Verdict.TRANSLATED, abi, guest,
                    "guest 只有 " + abi + " 库，宿主为 " + primary
                            + "，靠系统转译层（libndk_translation）加载，转译崩溃与引擎崩溃需区分");
        }
        // 2) 只有异位宽库：放行装入尝试并如实标注（旧版直接拒装）
        for (String abi : KNOWN_ABIS) {
            if (!guest.contains(abi)) continue;
            if (is64(abi) == hostProcess64) continue;
            // ARM 异位宽在 x86 宿主同样无法加载（转译层按位宽分进程），结论一致
            return new Result(Verdict.BITNESS_MISMATCH, abi, guest,
                    "guest 只有 " + abi + "（" + (is64(abi) ? "64" : "32") + " 位）库，宿主进程为 "
                            + (hostProcess64 ? "64" : "32") + " 位，native 库无法加载；"
                            + "允许装入尝试，App 若强依赖 native 库会崩溃或功能缺失，"
                            + "真机/同位宽环境更适合此 App");
        }
        // 3) 同位宽但架构宿主无转译（如 x86_64 库在 arm64 真机）
        String any = guest.iterator().next();
        return new Result(Verdict.UNSUPPORTED, any, guest,
                "guest 只有 " + guest + " 库，宿主 " + Arrays.toString(supportedAbis)
                        + " 无对应架构也无转译层，不支持装入");
    }

    /** 缓存键：路径+长度+修改时间，同路径 APK 被替换后自动失效（修旧缓存永不失效）。 */
    public static String cacheKey(String path, long length, long lastModified) {
        return path + "|" + length + "|" + lastModified;
    }
}
