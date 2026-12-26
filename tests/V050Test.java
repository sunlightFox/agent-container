import com.lucian.agentcontainer.agent.*;
import com.lucian.agentcontainer.harness.*;
import java.util.*;

/** v0.4.10 修复纯逻辑测试：搜索真点/EditText评分/MTOP/串包隔离/残留页/注册缩短/归因准。 */
public class V050Test {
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
        String host = "com.lucian.agentcontainer";
        String xhs = "com.xingin.xhs", tb = "com.taobao.taobao";

        // ③ 串包隔离：注册表写小红书、ping 自报淘宝 → 拒绝（旧版放宽会串）
        check("isolation reject ping other guest",
                GuestHeal.acceptPing(xhs, tb, xhs, tb, tb, host) == null);
        check("isolation error text",
                GuestHeal.isolationError(xhs, tb, "", host) != null
                        && GuestHeal.isolationError(xhs, tb, "", host).contains("串包隔离"));
        check("isolation activity other guest",
                GuestHeal.isolationError(xhs, xhs, tb, host) != null);
        check("isolation host guest unknown ok",
                GuestHeal.isolationError(xhs, host, "", host) == null);
        check("isolation exact ok",
                GuestHeal.isolationError(xhs, xhs, xhs, host) == null);
        check("accept exact still", GuestHeal.acceptPing(xhs, xhs, "", "", "", host) != null);
        check("accept entry exact host ping",
                GuestHeal.acceptPing(xhs, host, xhs, "", "", host) != null);

        // ② 残留页选择：淘宝 paused 残留 + 小红书前台 → 选小红书
        int idx = GuestHeal.chooseActivityIndex(
                new String[]{tb, xhs},
                new boolean[]{true, false}, new boolean[]{false, false},
                new boolean[]{false, false}, xhs, host);
        check("residual page skipped", idx == 1);
        // 只有残留淘宝页、小红书无 Activity → -1 不串
        check("only residual returns -1", GuestHeal.chooseActivityIndex(
                new String[]{tb}, new boolean[]{true}, new boolean[]{false},
                new boolean[]{false}, xhs, host) == -1);
        // finishing 跳过
        check("finishing skipped", GuestHeal.chooseActivityIndex(
                new String[]{xhs, xhs}, new boolean[]{false, false},
                new boolean[]{false, false}, new boolean[]{true, false},
                xhs, host) == 1);
        // 同包 paused fallback 可用
        check("same pkg paused fallback", GuestHeal.chooseActivityIndex(
                new String[]{xhs}, new boolean[]{true}, new boolean[]{false},
                new boolean[]{false}, xhs, host) == 0);

        // ④ 注册缩短参数
        check("poll 250ms", GuestHeal.DEFAULT_POLL_MS == 250);
        check("relaunch 12s", GuestHeal.DEFAULT_RELAUNCH_AFTER_MS == 12000);

        // ① 搜索占位定位本身（真点目标）
        Node placeholder = node(3, "TextView", "搜索宝贝、店铺", false);
        Node entryBox = node(2, "LinearLayout", "", true);
        entryBox.id = "search_box";
        entryBox.children.add(placeholder);
        Node root = node(0, "FrameLayout", "", false);
        root.children.add(entryBox);
        Node ph = AppAdapters.findSearchPlaceholder(root, tb);
        check("placeholder itself found", ph != null && ph.index == 3);
        check("entry ancestor still", AppAdapters.findSearchEntry(root, tb).index == 2);

        // EditText 评分：小隐藏框 vs 大搜索框选后者
        Node small = node(1, "EditText", "", false);
        small.editable = true; small.bounds = new int[]{0, 100, 40, 130};
        Node big = node(2, "EditText", "", false);
        big.editable = true; big.id = "search_input"; big.desc = "搜索宝贝";
        big.bounds = new int[]{0, 80, 900, 160};
        Node root2 = node(0, "FrameLayout", "", false);
        root2.children.add(small); root2.children.add(big);
        check("editable scoring picks search box",
                AppAdapters.findEditable(root2).index == 2);

        // MTOP 环境拦截：已提交+MTOP → ok+envBlocked
        AppAdapters.SearchVerify v = AppAdapters.verifySearchResults(
                treeOf("手机壳", "MTOP签名失败", "综合"), "手机壳");
        check("mtop env blocked ok", v.ok && v.envBlocked);
        check("mtop detect", "MTOP".equals(
                AppAdapters.detectMtopBlock(Arrays.asList("MTOP error"))));
        check("generic network not mtop",
                AppAdapters.detectMtopBlock(Arrays.asList("网络异常")) == null);
        AppAdapters.SearchVerify v2 = AppAdapters.verifySearchResults(
                treeOf("手机壳", "综合", "销量"), "手机壳");
        check("normal results ok not env", v2.ok && !v2.envBlocked);

        // Action mode touch 解析
        Action a = Action.parse("{\"action\":\"click\",\"index\":3,\"mode\":\"touch\"}");
        check("action mode touch", "touch".equals(a.mode) && a.index == 3);

        // ⑤ 归因准：富页面协议链接不判隐私弹窗
        List<String> rich = new ArrayList<>();
        rich.add("隐私政策"); rich.add("同意");
        for (int i = 0; i < 50; i++) rich.add("商品" + i);
        UiDiag.Result r = UiDiag.assess("com.x.Main", 200, 60, rich,
                Collections.emptyList(), 0);
        check("rich page not privacy dialog", r.kind == UiDiag.Kind.OK);
        // 稀疏协议页判隐私
        UiDiag.Result r2 = UiDiag.assess("com.x.Main", 10, 5,
                Arrays.asList("隐私政策", "同意并继续", "不同意"),
                Collections.emptyList(), 0);
        check("sparse privacy dialog", r2.kind == UiDiag.Kind.PRIVACY_DIALOG);
        // 自绘层+丰富控件判 OK 不误报
        UiDiag.Result r3 = UiDiag.assess("com.x.Main", 300, 80, rich,
                Arrays.asList("opaque-surface(SurfaceView)"), 0);
        check("opaque rich ok", r3.kind == UiDiag.Kind.OK);
        // 置信分级：转译嫌疑未证实 / 崩溃证据已证实
        SnapshotDiag.UiBlock b1 = SnapshotDiag.classifyUiBlock(
                "FIRST_FRAME_PENDING", "", true, true);
        check("translation suspect confidence",
                b1.kind == SnapshotDiag.UiBlockKind.TRANSLATION
                        && b1.confidence.contains("未证实"));
        SnapshotDiag.UiBlock b2 = SnapshotDiag.classifyUiBlock(
                "EMPTY_TREE", "TRANSLATION", true, true);
        check("translation confirmed confidence",
                b2.confidence.contains("已证实"));

        System.out.println("V050Test: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static Node treeOf(String... texts) {
        Node root = node(0, "FrameLayout", "", false);
        int i = 1;
        for (String t : texts) root.children.add(node(i++, "TextView", t, false));
        return root;
    }
}
