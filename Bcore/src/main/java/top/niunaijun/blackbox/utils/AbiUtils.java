package top.niunaijun.blackbox.utils;

import android.os.Build;
import android.os.Process;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * guest APK 的 ABI 判定（v0.4.7 重写，判定逻辑在 AbiLogic 纯逻辑类）。
 * 修复：①只认 ARM 目录、x86 库不识别；②armeabi-v7a 被 armeabi 前缀吞；
 * ③缓存以 File 路径为键永不失效（同路径换包仍用旧判定）——现键含长度+修改时间，
 * 且上限 64 条 LRU；④armeabi-only 在 64 位宿主直接拒装——现放行尝试并标注原因。
 */
public class AbiUtils {
    private static final String TAG = "AbiUtils";
    private static final int CACHE_MAX = 64;
    private static final Map<String, AbiUtils> sCache =
            new LinkedHashMap<String, AbiUtils>(16, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, AbiUtils> e) {
                    return size() > CACHE_MAX;
                }
            };

    private final Set<String> mLibs;
    private final AbiLogic.Result mResult;

    public static synchronized AbiUtils of(File apkFile) {
        String key = AbiLogic.cacheKey(apkFile.getAbsolutePath(), apkFile.length(), apkFile.lastModified());
        AbiUtils u = sCache.get(key);
        if (u == null) {
            u = new AbiUtils(apkFile);
            sCache.put(key, u);
        }
        return u;
    }

    /** 主动失效（装入/卸载后调用，防同路径同长度同 mtime 的极端替换）。 */
    public static synchronized void invalidate(File apkFile) {
        if (apkFile == null) { sCache.clear(); return; }
        String prefix = apkFile.getAbsolutePath() + "|";
        sCache.keySet().removeIf(k -> k.startsWith(prefix));
    }

    public static boolean isSupport(File apkFile) {
        return of(apkFile).result().installable();
    }

    /** 完整判定（含中文原因），装入流程据此标注转译/位宽不匹配。 */
    public static AbiLogic.Result evaluate(File apkFile) {
        AbiLogic.Result r = of(apkFile).result();
        Log.i(TAG, apkFile.getName() + " ABI 判定 " + r.verdict + " best=" + r.bestAbi
                + " guest=" + r.guestAbis + "：" + r.reason);
        return r;
    }

    /** guest 最佳 ABI（primaryCpuAbi/解压 native 库用），无库返回 null。 */
    public static String bestAbi(File apkFile) {
        return of(apkFile).result().bestAbi;
    }

    public AbiUtils(File apkFile) {
        List<String> names = new ArrayList<>();
        try (ZipFile zipFile = new ZipFile(apkFile)) {
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) names.add(entries.nextElement().getName());
        } catch (Exception e) {
            Log.w(TAG, "解析 APK ABI 失败 " + apkFile + "：" + e.getMessage());
        }
        mLibs = AbiLogic.parseLibAbis(names);
        mResult = AbiLogic.evaluate(mLibs, Build.SUPPORTED_ABIS, Process.is64Bit());
    }

    public AbiLogic.Result result() { return mResult; }

    public Set<String> libs() { return mLibs; }

    public boolean is64Bit() {
        return mLibs.contains("arm64-v8a") || mLibs.contains("x86_64");
    }

    public boolean is32Bit() {
        return mLibs.contains("armeabi") || mLibs.contains("armeabi-v7a") || mLibs.contains("x86");
    }

    public boolean isEmptyAib() {
        return mLibs.isEmpty();
    }
}
