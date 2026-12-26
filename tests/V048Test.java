import com.lucian.agentcontainer.agent.*;
import com.lucian.agentcontainer.harness.*;
import com.lucian.agentcontainer.remote.*;
import java.util.*;

/** v0.4.8 修复纯逻辑测试：freezer/UI归因/ANR/淘宝搜索闭环/snapshot动作。 */
public class V048Test {
    static int passed = 0, failed = 0;
    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }
    static Node node(int idx, String text, boolean clickable, boolean editable) {
        Node n = new Node();
        n.index = idx; n.text = text; n.clickable = clickable; n.editable = editable;
        n.visible = true; n.cls = editable ? "EditText" : "TextView";
        return n;
    }
    static Node tree(Node... kids) {
        Node root = new Node();
        root.index = 0; root.cls = "FrameLayout"; root.visible = true;
        root.children.addAll(Arrays.asList(kids));
        return root;
    }

    public static void main(String[] args) {
        // ① freezer 判定
        check("freezer ok", FreezerLogic.assess(true, 1000, true, 500).kind == FreezerLogic.Kind.OK);
        check("freezer suspect", FreezerLogic.assess(true, 120_000, false, 120_000).kind
                == FreezerLogic.Kind.FROZEN_SUSPECT
                && FreezerLogic.assess(true, 120_000, false, 120_000).wakeByLaunch);
        check("freezer stale", FreezerLogic.assess(true, 20_000, false, 20_000).kind
                == FreezerLogic.Kind.STALE);
        check("freezer no entry", FreezerLogic.assess(false, -1, false, -1).kind
                == FreezerLogic.Kind.NO_ENTRY);
        check("main blocked not frozen", FreezerLogic.assess(true, 1000, true, 30_000).kind
                == FreezerLogic.Kind.MAIN_BLOCKED);
        check("keepalive advice", FreezerLogic.keepAliveAdvice(false, false).contains("未运行")
                && FreezerLogic.keepAliveAdvice(true, true).contains("运行中"));

        // ② UI 不出归因
        check("ui ok", UiDiag.assess("com.a.Main", 100, 40,
                Arrays.asList("首页", "搜索"), Arrays.asList(), 100).kind == UiDiag.Kind.OK);
        check("ui first frame", UiDiag.assess("com.a.Splash", 5, 2,
                Arrays.asList(), Arrays.asList(), 100).kind == UiDiag.Kind.FIRST_FRAME_PENDING);
        check("ui privacy", UiDiag.assess("com.a.Main", 20, 10,
                Arrays.asList("隐私政策", "用户协议", "同意并继续", "不同意"),
                Arrays.asList(), 100).kind == UiDiag.Kind.PRIVACY_DIALOG);
        check("ui privacy needs both", !UiDiag.isPrivacyDialog(Arrays.asList("同意"))
                && UiDiag.isPrivacyDialog(Arrays.asList("隐私政策", "同意")));
        check("ui opaque", UiDiag.assess("com.a.Main", 10, 3,
                Arrays.asList(), Arrays.asList("opaque-surface(SurfaceView)"), 100).kind
                == UiDiag.Kind.OPAQUE_SURFACE);
        check("ui no activity", UiDiag.assess("", 0, 0,
                Arrays.asList(), Arrays.asList(), 100).kind == UiDiag.Kind.NO_ACTIVITY);
        check("ui anr", UiDiag.assess("com.a.Main", 100, 40,
                Arrays.asList("首页"), Arrays.asList(), 30_000).kind == UiDiag.Kind.ANR_SUSPECT);
        check("wait first frame budget", UiDiag.shouldWaitFirstFrame(
                UiDiag.Kind.FIRST_FRAME_PENDING, 1000, 4200)
                && !UiDiag.shouldWaitFirstFrame(UiDiag.Kind.FIRST_FRAME_PENDING, 5000, 4200)
                && !UiDiag.shouldWaitFirstFrame(UiDiag.Kind.PRIVACY_DIALOG, 1000, 4200));

        // ⑤ ANR 逻辑
        check("anr ok", AnrLogic.assess(500).kind == AnrLogic.Kind.OK);
        check("anr slow", AnrLogic.assess(6000).kind == AnrLogic.Kind.SLOW);
        check("anr blocked degrade", AnrLogic.assess(30_000).kind == AnrLogic.Kind.BLOCKED
                && AnrLogic.assess(30_000).retryAfterMs >= 5000);
        check("tree budget", AnrLogic.treeBudgetExceeded(AnrLogic.MAX_TREE_NODES, 10)
                && AnrLogic.treeBudgetExceeded(10, AnrLogic.TREE_BUDGET_MS + 1)
                && !AnrLogic.treeBudgetExceeded(406, 100));
        check("main timeout detect", AnrLogic.isMainTimeout("主线程执行超时（ANR 嫌疑）")
                && !AnrLogic.isMainTimeout("客人进程无响应"));
        check("crash classify anr", CrashClassify.classify(
                "ANR in com.xingin.xhs input dispatching timed out").kind == CrashClassify.Kind.ANR);
        check("crash classify frozen", CrashClassify.classify(
                "疑似被 freezer 冻结 心跳停滞 ping 超时").kind == CrashClassify.Kind.FROZEN);

        // ③ 淘宝搜索闭环
        Node searchPage = tree(node(1, "手机壳", false, true), node(2, "搜索", true, false),
                node(3, "取消", true, false));
        check("find submit", AppAdapters.findSubmitButton(searchPage) != null
                && AppAdapters.findSubmitButton(searchPage).index == 2);
        check("editable contains", AppAdapters.editableContains(searchPage, "手机壳")
                && !AppAdapters.editableContains(searchPage, "耳机"));
        Node results = tree(node(1, "手机壳 防摔", true, false), node(2, "综合", true, false),
                node(3, "销量", true, false), node(4, "价格", true, false),
                node(5, "筛选", true, false));
        check("verify results ok", AppAdapters.verifySearchResults(results, "手机壳").ok);
        Node stillSearch = tree(node(1, "手机壳", false, true), node(2, "搜索", true, false));
        check("verify not closed", !AppAdapters.verifySearchResults(stillSearch, "手机壳").ok);
        check("verify null tree", !AppAdapters.verifySearchResults(null, "x").ok);

        // ④ snapshot / key 动作
        Action snap = Action.parse("{\"action\":\"snapshot\"}");
        check("action snapshot", "snapshot".equals(snap.type) && !snap.isDangerous(""));
        Action key = Action.parse("{\"action\":\"key\",\"text\":\"enter\"}");
        check("action key enter", "key".equals(key.type) && "enter".equals(key.text));
        boolean badKey = false;
        try { Action.parse("{\"action\":\"key\",\"text\":\"power\"}"); }
        catch (Exception e) { badKey = true; }
        check("action key invalid rejected", badKey);
        check("remote snapshot detect", RemoteLogic.isSnapshotAction("{\"action\":\"snapshot\"}")
                && !RemoteLogic.isSnapshotAction("{\"action\":\"click\",\"text\":\"首页\"}"));
        check("heal needs guest snapshot/key", GuestHeal.needsGuestProcess("snapshot")
                && GuestHeal.needsGuestProcess("key"));

        // GuestState 新角标编解码
        Map<String, GuestState.Entry> map = new LinkedHashMap<>();
        GuestState.put(map, "com.a", GuestState.State.UI_BLANK, "首帧未到", 1);
        GuestState.put(map, "com.b", GuestState.State.ANR, "卡死", 2);
        GuestState.put(map, "com.c", GuestState.State.FROZEN, "冻结", 3);
        Map<String, GuestState.Entry> back = GuestState.decode(GuestState.encode(map));
        check("state v048 roundtrip", back.size() == 3
                && back.get("com.a").state == GuestState.State.UI_BLANK
                && back.get("com.b").state == GuestState.State.ANR
                && back.get("com.c").state == GuestState.State.FROZEN);

        System.out.println("V048Test: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
