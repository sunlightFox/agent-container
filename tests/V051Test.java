import com.lucian.agentcontainer.agent.*;
import com.lucian.agentcontainer.harness.*;
import java.util.*;

/** v0.4.11 Chrome 爬虫 skill 纯逻辑测试：网址判定/欢迎跳过/页面分类/结构化提取/目录。 */
public class V051Test {
    static int passed = 0, failed = 0;
    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }
    static Node node(int idx, String cls, String id, String text, String desc, boolean clickable) {
        Node n = new Node();
        n.index = idx; n.cls = cls; n.id = id; n.text = text; n.desc = desc;
        n.clickable = clickable; n.visible = true; n.enabled = true;
        n.bounds = new int[]{0, 0, 800, 100};
        return n;
    }
    static Node tree(Node... kids) {
        Node root = node(0, "FrameLayout", "", "", "", false);
        for (Node k : kids) root.children.add(k);
        return root;
    }

    public static void main(String[] args) {
        // 网址判定/规范化
        check("url https", BrowserSkill.isUrlLike("https://example.com/a?b=1"));
        check("url domain", "https://example.com/x".equals(BrowserSkill.normalizeUrl("example.com/x")));
        check("url www", BrowserSkill.isUrlLike("www.baidu.com"));
        check("url ip http", "http://192.168.1.1:8080/a".equals(BrowserSkill.normalizeUrl("192.168.1.1:8080/a")));
        check("url localhost", "http://localhost:3000".equals(BrowserSkill.normalizeUrl("localhost:3000")));
        check("search word not url", !BrowserSkill.isUrlLike("今天天气怎么样"));
        check("search phrase not url", BrowserSkill.normalizeUrl("hello world") == null);
        check("single word not url", !BrowserSkill.isUrlLike("weather"));
        check("search url google", BrowserSkill.searchUrl("a b", "").contains("google.com/search?q=a+b"));
        check("search url bing", BrowserSkill.searchUrl("x", "bing").contains("bing.com/search?q=x"));
        check("hostOf", "example.com".equals(BrowserSkill.hostOf("https://example.com/a")));

        // 欢迎页：有跳过项，绝不点登录
        Node welcome = tree(
                node(1, "TextView", "", "Welcome to Chrome", "", false),
                node(2, "Button", "", "Use without an account", "", true),
                node(3, "Button", "", "Sign in", "", true));
        check("classify welcome", BrowserSkill.classify(welcome, "FirstRun").kind
                == BrowserSkill.PageKind.WELCOME);
        Node skip = BrowserSkill.findWelcomeSkip(welcome);
        check("welcome skip found", skip != null && skip.index == 2);
        check("never sign in", BrowserSkill.isNeverAutoClick("Sign in"));
        check("skip not never", !BrowserSkill.isNeverAutoClick("Use without an account"));
        Node welcomeCn = tree(
                node(1, "TextView", "", "欢迎使用 Chrome", "", false),
                node(2, "Button", "", "不使用账号", "", true),
                node(3, "Button", "", "开启同步", "", true));
        check("welcome cn skip", BrowserSkill.findWelcomeSkip(welcomeCn).index == 2);

        // 网页判定：omnibox 域名
        Node omni = node(1, "EditText", "url_bar", "example.com", "", true);
        omni.editable = true;
        Node web = tree(omni, node(2, "ImageButton", "", "", "More options", true));
        BrowserSkill.PageState st = BrowserSkill.classify(web, "ChromeTabbedActivity");
        check("classify web", st.kind == BrowserSkill.PageKind.WEB);
        check("omnibox text", "example.com".equals(st.omniboxUrl));
        check("find omnibox", BrowserSkill.findOmnibox(web).index == 1);

        // 错误页 / 下载 / NTP
        Node err = tree(node(1, "TextView", "", "This site can't be reached", "", false),
                node(2, "TextView", "", "ERR_NAME_NOT_RESOLVED", "", false));
        check("classify error", BrowserSkill.classify(err, "").kind == BrowserSkill.PageKind.ERROR_PAGE);
        Node dl = tree(node(1, "TextView", "", "Download anyway", "", false));
        check("classify download", BrowserSkill.classify(dl, "").kind == BrowserSkill.PageKind.DOWNLOAD_PROMPT);
        Node ntp = tree(node(1, "TextView", "", "Search or type URL", "", false));
        check("classify ntp", BrowserSkill.classify(ntp, "").kind == BrowserSkill.PageKind.NTP);

        // 工具栏候选
        Node bar = tree(
                node(1, "ImageButton", "", "", "Forward", true),
                node(2, "ImageButton", "", "", "Switch or close tabs", true),
                node(3, "ImageButton", "", "", "More options", true));
        check("forward candidate", BrowserSkill.findByDesc(bar, BrowserSkill.FORWARD_DESCS).index == 1);
        check("tabs candidate", BrowserSkill.findByDesc(bar, BrowserSkill.TAB_SWITCHER_DESCS).index == 2);
        check("menu candidate", BrowserSkill.findByDesc(bar, BrowserSkill.MENU_DESCS).index == 3);

        // 结构化提取
        String html = "<html><head><title> 示例 &amp; 标题 </title>"
                + "<meta name=\"description\" content=\"页面描述\">"
                + "<script>var x='<a href=\"/bad\">bad</a>';</script></head><body>"
                + "<h1>主标题</h1><h2>小节</h2><p>正文第一段。</p>"
                + "<a href=\"/a\">链接A</a><a href=\"https://other.com/b\">链接B</a>"
                + "<a href=\"/a\">重复</a><a href=\"#frag\">锚</a>"
                + "<a href=\"javascript:void(0)\">JS</a>"
                + "<a href=\"rel/c.html\">相对</a></body></html>";
        BrowserSkill.Extract ex = BrowserSkill.extractHtml(html, "https://example.com/dir/page");
        check("extract title", "示例 & 标题".equals(ex.title));
        check("extract desc", "页面描述".equals(ex.description));
        check("extract headings", ex.headings.size() == 2 && ex.headings.get(0).contains("主标题"));
        check("extract links dedupe+filter", ex.links.size() == 3);
        check("extract href absolute", "https://example.com/a".equals(ex.links.get(0).href));
        check("extract href relative dir", "https://example.com/dir/rel/c.html".equals(ex.links.get(2).href));
        check("extract text body", ex.text.contains("正文第一段") && !ex.text.contains("var x"));
        check("extract format", ex.format(40, 6000).contains("[extract]") && ex.format(40, 6000).contains("链接A"));

        // 动作目录与适配表
        check("catalog open_url", BrowserSkill.catalog().containsKey("open_url"));
        check("catalog extract", BrowserSkill.catalog().containsKey("extract"));
        check("catalog search", BrowserSkill.catalog().containsKey("web_search"));
        check("chrome adapter", AppAdapters.forPackage("com.android.chrome") != null
                && "Chrome".equals(AppAdapters.forPackage("com.android.chrome").name));
        check("pick browser", "com.android.chrome".equals(BrowserSkill.pickBrowser(
                Arrays.asList("com.taobao.taobao", "com.android.chrome"))));
        check("pick none", BrowserSkill.pickBrowser(Arrays.asList("com.taobao.taobao")) == null);

        // Action 解析新动作
        Action a1 = Action.parse("{\"action\":\"open_url\",\"uri\":\"example.com\"}");
        check("action open_url", "open_url".equals(a1.type) && "example.com".equals(a1.uri));
        Action a2 = Action.parse("{\"action\":\"web_search\",\"text\":\"天气\",\"engine\":\"bing\"}");
        check("action web_search engine", "bing".equals(a2.component));
        Action a3 = Action.parse("{\"action\":\"extract\"}");
        check("action extract", "extract".equals(a3.type));
        boolean threw = false;
        try { Action.parse("{\"action\":\"open_url\"}"); } catch (Exception e) { threw = true; }
        check("action open_url needs uri", threw);

        // 表单字段
        Node form = tree(node(1, "EditText", "q", "", "Search", true),
                node(2, "Button", "", "Go", "", true));
        form.children.get(0).editable = true;
        check("form fields", BrowserSkill.formFields(form).size() == 1);
        check("extract tree", BrowserSkill.extractTree(form).contains("表单字段 1"));


        // ---- 克隆引用真机包 ----
        CloneRef.Ref ref = CloneRef.decide("com.x", "/data/app/com.x/base.apk",
                java.util.Arrays.asList("/data/app/com.x/split_config.apk"),
                java.util.Arrays.asList(true), 10, 1000);
        check("clone reference mode", ref.isReference() && ref.splitDirs.size() == 1);
        check("clone reference no split", CloneRef.decide("com.y", "/data/app/com.y/base.apk",
                null, null, 1, 1).isReference());
        CloneRef.Ref bad = CloneRef.decide("com.z", "/data/app/com.z/base.apk",
                java.util.Arrays.asList("/data/app/com.z/split_a.apk", "/gone/split_b.apk"),
                java.util.Arrays.asList(true, false), 2, 2);
        check("clone split fallback", !bad.isReference()
                && bad.note.contains("回退复制") && bad.note.contains("split_b"));
        check("clone empty source fallback",
                !CloneRef.decide("com.w", "", null, null, 0, 0).isReference());
        check("host ok", CloneRef.hostState(ref, true, "/data/app/com.x/base.apk", 10, 1000, true)
                == CloneRef.HostState.OK);
        check("host updated version", CloneRef.hostState(ref, true, "/data/app/com.x/base.apk", 11, 1000, true)
                == CloneRef.HostState.UPDATED);
        check("host updated path", CloneRef.hostState(ref, true, "/data/app/com.x-2/base.apk", 10, 1000, true)
                == CloneRef.HostState.UPDATED);
        check("host gone uninstalled", CloneRef.hostState(ref, false, null, 0, 0, false)
                == CloneRef.HostState.HOST_GONE);
        check("host gone path missing", CloneRef.hostState(ref, true, "/data/app/com.x/base.apk", 10, 1000, false)
                == CloneRef.HostState.HOST_GONE);
        java.util.Map<String, CloneRef.Ref> cmap = new java.util.LinkedHashMap<>();
        cmap.put(ref.pkg, ref); cmap.put(bad.pkg, bad);
        java.util.Map<String, CloneRef.Ref> back = CloneRef.decode(CloneRef.encode(cmap));
        check("clone encode roundtrip", back.size() == 2
                && back.get("com.x").isReference()
                && back.get("com.x").splitDirs.size() == 1
                && back.get("com.x").versionCode == 10
                && !back.get("com.z").isReference());
        check("clone describe", CloneRef.describe(ref).contains("引用宿主包")
                && CloneRef.describe(bad).contains("回退复制"));


        // ---- 桌面外观跟随本机 / 取消自动镜像 ----
        check("dark uiMode", DesktopLook.isDark(0x20) && !DesktopLook.isDark(0x10)
                && !DesktopLook.isDark(0));
        check("grid columns", DesktopLook.gridColumns(360) == 4
                && DesktopLook.gridColumns(480) == 5 && DesktopLook.gridColumns(800) == 6);
        check("palette dark/light differ", DesktopLook.palette(true).dockArgb
                != DesktopLook.palette(false).dockArgb);
        check("search filter", DesktopLook.matchesSearch("淘宝", "com.taobao.taobao", "淘")
                && DesktopLook.matchesSearch("淘宝", "com.taobao.taobao", "")
                && !DesktopLook.matchesSearch("淘宝", "com.taobao.taobao", "京东"));

        System.out.println("V051Test: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
