import com.lucian.agentcontainer.agent.Node;
import com.lucian.agentcontainer.harness.AppAdapters;
import com.lucian.agentcontainer.harness.CommandParse;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** v0.4.5 五 App 专属适配层 + 本地命令解析纯逻辑测试。 */
public class AppAdaptersTest {
    static int passed = 0, failed = 0;
    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }
    static Node node(int idx, String text, boolean clickable, boolean editable, String id) {
        Node n = new Node();
        n.index = idx; n.text = text; n.clickable = clickable; n.editable = editable; n.id = id;
        n.cls = editable ? "EditText" : "TextView";
        return n;
    }

    public static void main(String[] args) {
        // 五 App 齐全
        check("fourteen adapters incl chrome+wechat", AppAdapters.all().size() == 14);
        check("xhs", AppAdapters.forPackage("com.xingin.xhs").name.equals("小红书"));
        check("bili", AppAdapters.forPackage("tv.danmaku.bili") != null);
        check("weibo", AppAdapters.forPackage("com.sina.weibo") != null);
        check("zhihu", AppAdapters.forPackage("com.zhihu.android") != null);
        check("douyin", AppAdapters.forPackage("com.ss.android.ugc.aweme") != null);
        check("unknown null", AppAdapters.forPackage("com.example.moect") == null
                && AppAdapters.forPackage(null) == null);
        for (AppAdapters.Adapter a : AppAdapters.all()) {
            check(a.pkg + " fields complete", a.tabs.length > 0 && a.searchTexts.length > 0
                    && a.publishTexts.length > 0 && a.loginWallTexts.length > 0
                    && !a.opaqueNotes.isEmpty() && !a.strategy.isEmpty());
        }

        // 登录墙检测：强特征命中，单独「登录」不误报
        check("xhs login wall", "手机号登录".equals(AppAdapters.detectLoginWall(
                "com.xingin.xhs", Arrays.asList("欢迎来到小红书", "手机号登录", "微信登录"))));
        check("bili login wall", AppAdapters.detectLoginWall(
                "tv.danmaku.bili", Arrays.asList("扫码登录", "密码登录")) != null);
        check("douyin login wall", AppAdapters.detectLoginWall(
                "com.ss.android.ugc.aweme", Arrays.asList("一键登录", "其他方式")) != null);
        check("plain login button not wall", AppAdapters.detectLoginWall(
                "com.xingin.xhs", Arrays.asList("首页", "登录", "发现")) == null);
        check("no wall on home", AppAdapters.detectLoginWall(
                "com.zhihu.android", Arrays.asList("推荐", "热榜", "搜索")) == null);
        check("unknown pkg no wall", AppAdapters.detectLoginWall(
                "com.example.moect", Arrays.asList("手机号登录")) == null);

        // snapshot 提示：登录墙优先 + 当前页入口；未知 App 无提示
        String hint = AppAdapters.snapshotHint("com.xingin.xhs",
                Arrays.asList("首页", "消息", "我", "搜索", "手机号登录"));
        check("hint login wall", hint.contains("登录墙") && hint.contains("不要绕登录"));
        check("hint tabs", hint.contains("首页/消息/我"));
        check("hint search entry", hint.contains("搜索入口"));
        check("hint unknown empty", AppAdapters.snapshotHint("com.example.moect",
                Arrays.asList("首页")).isEmpty());
        check("hint empty texts", AppAdapters.snapshotHint("com.xingin.xhs",
                Collections.emptyList()).isEmpty());

        // 系统提示注入文本
        String prompt = AppAdapters.promptFor("com.ss.android.ugc.aweme");
        check("prompt douyin", prompt.contains("抖音") && prompt.contains("登录墙")
                && prompt.contains("不要绕登录") && prompt.contains("搜索"));
        check("prompt unknown empty", AppAdapters.promptFor("com.example.moect").isEmpty());

        // 搜索入口/可输入框定位
        Node root = node(0, "", false, false, "");
        root.children.add(node(1, "首页", true, false, ""));
        root.children.add(node(2, "搜索", true, false, ""));
        root.children.add(node(3, "推荐", true, false, ""));
        check("find search by text", AppAdapters.findSearchEntry(root, "com.xingin.xhs").index == 2);
        check("find search generic unknown pkg", AppAdapters.findSearchEntry(root, "com.example.x").index == 2);
        check("no editable yet", AppAdapters.findEditable(root) == null);
        root.children.add(node(4, "", false, true, "et_search"));
        check("find editable", AppAdapters.findEditable(root).index == 4);
        Node root2 = node(0, "", false, false, "");
        root2.children.add(node(1, "", true, false, "search_icon"));
        check("find search by id", AppAdapters.findSearchEntry(root2, "com.zhihu.android").index == 1);
        Node root3 = node(0, "", false, false, "");
        root3.children.add(node(1, "首页", true, false, ""));
        check("no search entry null", AppAdapters.findSearchEntry(root3, "com.xingin.xhs") == null);

        // 本地命令解析
        check("click index", CommandParse.parseClick("12").isIndex()
                && CommandParse.parseClick("12").index == 12);
        check("click hash index", CommandParse.parseClick("#3").index == 3);
        check("click text", !CommandParse.parseClick("首页").isIndex()
                && CommandParse.parseClick("首页").text.equals("首页"));
        check("click text with digits", CommandParse.parseClick("35元").text.equals("35元"));
        CommandParse.InputArg ia = CommandParse.parseInput("5 午餐 35 元");
        check("input parse", ia != null && ia.index == 5 && ia.text.equals("午餐 35 元"));
        check("input hash", CommandParse.parseInput("#5 hello").index == 5);
        check("input missing text null", CommandParse.parseInput("5") == null);
        check("input non-index null", CommandParse.parseInput("搜索框 hello") == null);
        check("direction en", "up".equals(CommandParse.parseDirection("up"))
                && "left".equals(CommandParse.parseDirection("LEFT")));
        check("direction zh", "down".equals(CommandParse.parseDirection("下"))
                && "right".equals(CommandParse.parseDirection("右滑")));
        check("direction invalid", CommandParse.parseDirection("斜") == null
                && CommandParse.parseDirection("") == null);

        List<String> tabs = AppAdapters.presentTabs("com.sina.weibo",
                Arrays.asList("首页", "发现", "我", "别的"));
        check("present tabs weibo", tabs.equals(Arrays.asList("首页", "发现", "我")));

        System.out.println("AppAdaptersTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
