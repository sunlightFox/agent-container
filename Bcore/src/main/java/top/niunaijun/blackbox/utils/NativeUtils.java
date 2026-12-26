package top.niunaijun.blackbox.utils;

import android.os.Build;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * guest native 库解压（v0.4.7 修复）。
 * 旧版只试 Build.CPU_ABI + "armeabi"：x86_64 模拟器上 arm64-only guest 的
 * 库根本不解压（6 App 崩/UI 不出的疑似根因之一），armeabi-v7a 也解压不到。
 * 现按 AbiLogic 偏好序（宿主 ABI → 转译 ABI）选最佳 guest ABI 解压；
 * 同名同长度但内容已变的库用 CRC 校验决定是否覆盖（重装新版防旧库残留）。
 */
public class NativeUtils {
    public static final String TAG = "VirtualM";

    public static void copyNativeLib(File apk, File nativeLibDir) throws Exception {
        long startTime = System.currentTimeMillis();
        if (!nativeLibDir.exists()) {
            nativeLibDir.mkdirs();
        }
        AbiLogic.Result abi = AbiUtils.evaluate(apk);
        List<String> order = new ArrayList<>();
        if (abi.bestAbi != null) order.add(abi.bestAbi);
        for (String a : AbiLogic.hostPreference(Build.SUPPORTED_ABIS)) {
            if (!order.contains(a)) order.add(a);
        }
        for (String a : AbiLogic.KNOWN_ABIS) {
            if (!order.contains(a)) order.add(a);
        }
        try (ZipFile zipfile = new ZipFile(apk.getAbsolutePath())) {
            for (String cpuArch : order) {
                if (findAndCopyNativeLib(zipfile, cpuArch, nativeLibDir)) {
                    Log.i(TAG, "native 库已解压 abi=" + cpuArch + " verdict=" + abi.verdict
                            + "（" + abi.reason + "）");
                    return;
                }
            }
            Log.i(TAG, "guest 无 native 库可解压 verdict=" + abi.verdict);
        } finally {
            Log.d(TAG, "Done! +" + (System.currentTimeMillis() - startTime) + "ms");
        }
    }

    private static boolean findAndCopyNativeLib(ZipFile zipfile, String cpuArch, File nativeLibDir) throws Exception {
        String libPrefix = "lib/" + cpuArch + "/";
        boolean findSo = false;
        byte[] buffer = new byte[8192];
        Enumeration<? extends ZipEntry> e = zipfile.entries();
        while (e.hasMoreElements()) {
            ZipEntry entry = e.nextElement();
            String entryName = entry.getName();
            if (!entryName.endsWith(".so") || !entryName.startsWith(libPrefix)) {
                continue;
            }
            findSo = true;
            String libName = entryName.substring(entryName.lastIndexOf('/') + 1);
            File libFile = new File(nativeLibDir, libName);
            if (libFile.exists() && libFile.length() == entry.getSize()
                    && entry.getCrc() != -1 && crcOf(libFile) == entry.getCrc()) {
                Log.d(TAG, libName + " 内容未变 skip copy");
                continue;
            }
            Log.d(TAG, "copy so " + entry.getName());
            try (InputStream in = zipfile.getInputStream(entry);
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(libFile))) {
                copySo(buffer, in, out);
            }
        }
        return findSo;
    }

    private static long crcOf(File f) {
        CRC32 crc = new CRC32();
        byte[] buf = new byte[8192];
        try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
            int n;
            while ((n = in.read(buf)) > 0) crc.update(buf, 0, n);
        } catch (IOException e) {
            return -1;
        }
        return crc.getValue();
    }

    private static void copySo(byte[] buffer, InputStream input, OutputStream output) throws IOException {
        BufferedInputStream bufferedInput = new BufferedInputStream(input);
        int count;
        while ((count = bufferedInput.read(buffer)) > 0) {
            output.write(buffer, 0, count);
        }
        output.flush();
    }
}
