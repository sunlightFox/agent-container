import com.lucian.agentcontainer.agent.*;
import com.lucian.agentcontainer.harness.*;
import java.util.*;

/** v0.4.9 修复纯逻辑测试：占位搜索入口/注册表GC/无返回归因/key字段/UI攻坚区分。 */
public class V049Test {
    static int passed = 0, failed = 0;
    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }
    static Node node(int idx, String cls, String text, boolean clickable) {
        Node n = new Node();
        n.index = idx; n.cls = cls; n.text = text; n.clickable = clickable;
        n.visible = true; n.enabled = true;
        return n;
    }

    public static void main(String[] args) {
        // ① 搜索占位 TextView：命中占位文字返回可点祖先
        Node placeholder = node(3, "TextView", "搜索宝贝、店铺", false);
        Node entryBox = node(2, "LinearLayout", "", true);
        entryBox.id = "search_box";
        entryBox.children.add(placeholder);
        Node root = node(0, "FrameLayout", "", false);
        root.children.add(entryBox);
        Node hit = AppAdapters.findSearchEntry(root, "com.taobao.taobao");
        check("placeholder returns clickable ancestor", hit != null && hit.index == 2 && hit.clickable);

        // 占位热词（不含搜索）靠祖先 id 含 search 识别
        Node hot = node(3, "TextView", "连衣裙", false);
        Node hotBox = node(2, "RelativeLayout", "", true);
        hotBox.id = "tb_search_container";
        hotBox.children.add(hot);
        Node root2 = node(0, "FrameLayout", "", false);
        root2.children.add(hotBox);
        Node hit2 = AppAdapters.findSearchEntry(root2, "com.taobao.taobao");
        check("hotword placeholder via ancestor id", hit2 != null && hit2.index == 2);

        // 本身可点的入口不被祖先替换
        Node direct = node(1, "TextView", "搜索", true);
        Node root3 = node(0, "FrameLayout", "", false);
        root3.children.add(direct);
        check("clickable entry itself", AppAdapters.findSearchEntry(root3, null).index == 1);

        // ③ 注册表 GC：103 条堆积清理
        long now = 1_000_000_000L;
        List<GuestHeal.Entry> entries = new ArrayList<>();
        for (int i = 0; i < 103; i++) {
            GuestHeal.Entry e = new GuestHeal.Entry();
            e.pid = 1000 + i;
            e.socket = "agentcontainer-agent-" + (1000 + i);
            e.guestPackage = "com.app" + (i % 12);
            e.ts = now - i * 60_000L; // 越靠后越旧，最旧 102 分钟前
            e.file = "/tmp/" + e.pid + ".json";
            entries.add(e);
        }
        List<GuestHeal.Entry> drop = GuestHeal.planRegistryGc(entries, now);
        int keep = entries.size() - drop.size();
        check("registry gc caps entries", keep <= GuestHeal.REGISTRY_MAX_ENTRIES && keep > 0);
        check("registry gc drops most", drop.size() >= 103 - GuestHeal.REGISTRY_MAX_ENTRIES);
        // 同 socket 去重只留最新
        List<GuestHeal.Entry> dup = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            GuestHeal.Entry e = new GuestHeal.Entry();
            e.socket = "same"; e.guestPackage = "com.a"; e.ts = now - i * 1000;
            dup.add(e);
        }
        check("registry gc dedup socket", GuestHeal.planRegistryGc(dup, now).size() == 2);
        // 新鲜少量条目不删
        List<GuestHeal.Entry> few = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            GuestHeal.Entry e = new GuestHeal.Entry();
            e.socket = "s" + i; e.guestPackage = "com.app" + i; e.ts = now - 1000;
            few.add(e);
        }
        check("registry gc keeps fresh", GuestHeal.planRegistryGc(few, now).isEmpty());
        // 候选上限
        List<GuestHeal.Entry> many = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            GuestHeal.Entry e = new GuestHeal.Entry();
            e.socket = "s" + i; e.guestPackage = "com.target"; e.ts = now - i * 100;
            many.add(e);
        }
        check("ping candidates capped",
                GuestHeal.matchCandidates(many, "com.target", "com.host", now, 15000).size()
                        == GuestHeal.MAX_PING_CANDIDATES);

        // ④ snapshot 无返回归因
        check("no-return main timeout", SnapshotDiag.classifyNoReturn(
                "IllegalStateException: 主线程执行超时（ANR 嫌疑）", 30000, "").kind
                == SnapshotDiag.NoReturnKind.MAIN_TIMEOUT);
        check("no-return socket timeout frozen", SnapshotDiag.classifyNoReturn(
                "SocketTimeoutException: Read timed out", 60000, "疑似被 freezer 冻结").advice
                .contains("冻结"));
        check("no-return process died", SnapshotDiag.classifyNoReturn(
                "IllegalStateException: 客人进程无响应", -1, "").kind
                == SnapshotDiag.NoReturnKind.PROCESS_DIED);
        check("no-return connect fail", SnapshotDiag.classifyNoReturn(
                "ConnectException: Connection refused", -1, "").kind
                == SnapshotDiag.NoReturnKind.CONNECT_FAIL);
        check("no-return empty", SnapshotDiag.classifyNoReturn(
                "控件树无返回", -1, "").kind == SnapshotDiag.NoReturnKind.EMPTY_RESULT);

        // ⑤ key 字段：back 不变 enter
        check("key field back", "back".equals(
                Action.parse("{\"action\":\"key\",\"key\":\"back\"}").text));
        check("key field wins over text", "back".equals(
                Action.parse("{\"action\":\"key\",\"key\":\"back\",\"text\":\"enter\"}").text));
        check("key text compat", "enter".equals(
                Action.parse("{\"action\":\"key\",\"text\":\"enter\"}").text));
        check("key keyName", "done".equals(
                Action.parse("{\"action\":\"key\",\"keyName\":\"done\"}").text));
        boolean bad = false;
        try { Action.parse("{\"action\":\"key\",\"key\":\"power\"}"); }
        catch (Exception e) { bad = true; }
        check("key invalid field rejected", bad);

        // ⑥ UI 攻坚区分
        check("ui block translation arm-only", SnapshotDiag.classifyUiBlock(
                "FIRST_FRAME_PENDING", "UNKNOWN", true, true).kind
                == SnapshotDiag.UiBlockKind.TRANSLATION);
        check("ui block engine", SnapshotDiag.classifyUiBlock(
                "NO_ACTIVITY", "ENGINE", false, true).kind
                == SnapshotDiag.UiBlockKind.ENGINE);
        check("ui block privacy", SnapshotDiag.classifyUiBlock(
                "PRIVACY_DIALOG", "UNKNOWN", true, true).kind
                == SnapshotDiag.UiBlockKind.PRIVACY);
        check("ui block opaque", SnapshotDiag.classifyUiBlock(
                "OPAQUE_SURFACE", "UNKNOWN", false, false).kind
                == SnapshotDiag.UiBlockKind.OPAQUE);
        check("ui block unknown evidence", SnapshotDiag.classifyUiBlock(
                "EMPTY_TREE", "UNKNOWN", false, true).kind
                == SnapshotDiag.UiBlockKind.UNKNOWN);

        System.out.println("V049Test: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
