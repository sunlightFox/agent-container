import com.lucian.agentcontainer.agent.*;
import com.lucian.agentcontainer.harness.*;
import top.niunaijun.blackbox.utils.AbiLogic;
import java.util.*;

/** v0.4.7 修复纯逻辑测试：ABI 判定/缓存键、状态标记、崩溃归因、注册证据、淘宝适配。 */
public class V047Test {
    static int passed = 0, failed = 0;
    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }
    static Set<String> abis(String... a) { return new LinkedHashSet<>(Arrays.asList(a)); }

    public static void main(String[] args) {
        String[] x64 = {"x86_64", "x86"};
        String[] arm64 = {"arm64-v8a", "armeabi-v7a", "armeabi"};

        // AbiLogic 解析：armeabi-v7a 不被 armeabi 吞，x86 识别
        Set<String> parsed = AbiLogic.parseLibAbis(Arrays.asList(
                "lib/armeabi-v7a/liba.so", "lib/x86_64/libb.so", "lib/arm64-v8a/libc.so",
                "classes.dex", "lib/armeabi-v7a/notso.txt", "assets/lib/x86/libd.so"));
        check("parse abis exact", parsed.equals(abis("armeabi-v7a", "x86_64", "arm64-v8a")));

        // x86_64 模拟器：arm64 guest 转译，armeabi-only 位宽不匹配放行，x86_64 原生，无库放行
        AbiLogic.Result r = AbiLogic.evaluate(abis("arm64-v8a"), x64, true);
        check("arm64 on x64 translated", r.verdict == AbiLogic.Verdict.TRANSLATED
                && "arm64-v8a".equals(r.bestAbi) && r.installable() && r.reason.contains("转译"));
        r = AbiLogic.evaluate(abis("armeabi-v7a"), x64, true);
        check("armeabi on x64 mismatch installable", r.verdict == AbiLogic.Verdict.BITNESS_MISMATCH
                && r.installable() && r.reason.contains("无法加载"));
        r = AbiLogic.evaluate(abis("x86_64", "arm64-v8a"), x64, true);
        check("x64 native preferred", r.verdict == AbiLogic.Verdict.NATIVE && "x86_64".equals(r.bestAbi));
        r = AbiLogic.evaluate(abis(), x64, true);
        check("no native ok", r.verdict == AbiLogic.Verdict.NO_NATIVE && r.installable());
        // arm64 真机：x86_64-only 不支持，armeabi-v7a 在 64 进程位宽不匹配
        r = AbiLogic.evaluate(abis("x86_64"), arm64, true);
        check("x64 on arm unsupported", r.verdict == AbiLogic.Verdict.UNSUPPORTED && !r.installable());
        r = AbiLogic.evaluate(abis("armeabi-v7a"), arm64, true);
        check("armeabi on arm64 mismatch", r.verdict == AbiLogic.Verdict.BITNESS_MISMATCH);
        r = AbiLogic.evaluate(abis("arm64-v8a", "armeabi-v7a"), arm64, true);
        check("arm64 native on arm", r.verdict == AbiLogic.Verdict.NATIVE && "arm64-v8a".equals(r.bestAbi));
        // 缓存键随长度/mtime 变（同路径换包失效）
        check("cache key changes", !AbiLogic.cacheKey("/a.apk", 100, 1).equals(AbiLogic.cacheKey("/a.apk", 101, 1))
                && !AbiLogic.cacheKey("/a.apk", 100, 1).equals(AbiLogic.cacheKey("/a.apk", 100, 2))
                && AbiLogic.cacheKey("/a.apk", 100, 1).equals(AbiLogic.cacheKey("/a.apk", 100, 1)));

        // GuestState 编解码与推断
        Map<String, GuestState.Entry> map = new LinkedHashMap<>();
        GuestState.put(map, "com.a", GuestState.State.INSTALL_FAILED, "原因|含管道\n换行", 123);
        GuestState.put(map, "com.b", GuestState.State.ABI_WARN, "armeabi", 456);
        GuestState.put(map, "com.c", GuestState.State.OK, "", 789);
        Map<String, GuestState.Entry> back = GuestState.decode(GuestState.encode(map));
        check("state roundtrip", back.size() == 2
                && back.get("com.a").state == GuestState.State.INSTALL_FAILED
                && back.get("com.a").reason.contains("含管道") && back.get("com.a").ts == 123
                && back.get("com.b").state == GuestState.State.ABI_WARN);
        check("state from install fail", GuestState.fromInstallResult("装入失败：x") == GuestState.State.INSTALL_FAILED);
        check("state from abi warn", GuestState.fromInstallResult("装入完成（ABI 警告 BITNESS_MISMATCH：y）") == GuestState.State.BITNESS);
        check("state from translated", GuestState.fromInstallResult("装入完成（ABI 警告 TRANSLATED：y）") == GuestState.State.TRANSLATED);
        check("state from ok", GuestState.fromInstallResult("装入完成：a.apk") == GuestState.State.OK);
        check("looks crashed", GuestState.looksCrashed("启动失败（无启动页面）") && !GuestState.looksCrashed("已启动：x"));

        // CrashClassify 三类区分
        check("crash translation", CrashClassify.classify(
                "FATAL SIGSEGV libndk_translation.so guest crash").kind == CrashClassify.Kind.TRANSLATION);
        check("crash engine", CrashClassify.classify(
                "SIGSEGV libblackbox.so BActivityThread").kind == CrashClassify.Kind.ENGINE);
        check("crash native load", CrashClassify.classify(
                "UnsatisfiedLinkError dlopen failed wrong ELF class").kind == CrashClassify.Kind.APP_NATIVE_LOAD);
        check("crash app", CrashClassify.classify(
                "FATAL EXCEPTION AndroidRuntime com.example").kind == CrashClassify.Kind.APP);
        check("crash unknown", CrashClassify.classify("随便一段").kind == CrashClassify.Kind.UNKNOWN);

        // GuestHeal 注册证据放宽 + 包名 socket
        check("pkg socket name", GuestHeal.pkgSocketName("com.taobao.taobao")
                .equals("agentcontainer-guest-com.taobao.taobao"));
        check("accept ping exact", GuestHeal.acceptPing("com.a", "com.a", "", "", "") != null);
        check("accept entry exact", GuestHeal.acceptPing("com.a", "com.host", "com.a", "", "", "com.host") != null);
        check("accept activity exact", GuestHeal.acceptPing("com.a", "", "", "com.a", "") != null);
        check("accept process match", GuestHeal.acceptPing("com.a", "", "", "", "com.a:push") != null);
        check("reject other guest", GuestHeal.acceptPing("com.a", "com.b", "com.b", "com.b", "com.b") == null);
        check("reject empty", GuestHeal.acceptPing("com.a", "", "", "", "com.lucian.agentcontainer:p0") == null);

        // 淘宝适配
        AppAdapters.Adapter tb = AppAdapters.forPackage("com.taobao.taobao");
        check("taobao adapter", tb != null && tb.name.equals("淘宝"));
        check("taobao search entry", "搜索宝贝、店铺".equals(
                AppAdapters.presentSearchEntry("com.taobao.taobao", Arrays.asList("搜索宝贝、店铺", "首页"))));
        check("taobao prompt search flow", AppAdapters.promptFor("com.taobao.taobao").contains("搜索流程")
                && AppAdapters.promptFor("com.taobao.taobao").contains("不要在首页搜索框直接 input"));
        check("taobao login wall", AppAdapters.detectLoginWall("com.taobao.taobao",
                Arrays.asList("淘宝账号登录")) != null);
        check("fourteen adapters", AppAdapters.all().size() == 14);

        System.out.println("V047Test: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
