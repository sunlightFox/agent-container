package ai.koog.utils.io;

import kotlinx.coroutines.CoroutineDispatcher;
import kotlinx.coroutines.Dispatchers;

/**
 * 兼容垫片（自有代码，v0.4.3）：补齐 Koog 1.5.0 在 Android 上的缺失类。
 *
 * 根因：ai.koog:http-client-okhttp:1.5.0 只有 standard-jvm 变体，其字节码
 * 引用 ai.koog:utils 的 JVM actual 类 Coroutines_jvmKt（扩展函数
 * Dispatchers.suitableForIO）；但在 Android 上 ai.koog:utils 解析到
 * utils-android 变体，只提供 Coroutines_androidKt，于是真机聊天时
 * NoClassDefFoundError: Lai/koog/utils/io/Coroutines_jvmKt;。
 * utils-jvm 与 utils-android 有 24 个同名类，不能直接加 utils-jvm 依赖
 * （duplicate class），故只补这一个缺失类，方法签名与实现与上游
 * Coroutines.jvm.kt / Coroutines.android.kt 一致：返回 Dispatchers.IO。
 * 上游 Koog 为 Apache-2.0，见 THIRD-PARTY.md / LICENSE-KOOG.txt。
 * 若将来 Koog 提供 http-client-okhttp 的 Android 变体，应删除本垫片。
 */
public final class Coroutines_jvmKt {
    private Coroutines_jvmKt() {}

    public static CoroutineDispatcher getSuitableForIO(Dispatchers dispatchers) {
        if (dispatchers == null) throw new NullPointerException("<this>");
        return Dispatchers.getIO();
    }
}
