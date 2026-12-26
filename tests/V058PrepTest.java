import com.lucian.agentcontainer.agent.Action;
import com.lucian.agentcontainer.agent.GuestHeal;
import com.lucian.agentcontainer.agent.Node;
import com.lucian.agentcontainer.harness.AppAdapters;
import com.lucian.agentcontainer.harness.BrowserSkill;
import com.lucian.agentcontainer.harness.CrashClassify;
import com.lucian.agentcontainer.harness.FreezerLogic;
import com.lucian.agentcontainer.harness.GuestState;
import com.lucian.agentcontainer.harness.SnapshotDiag;
import com.lucian.agentcontainer.harness.UiDiag;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v058 代码组补测（基线 v0.4.16 / deliverables-v057，单测 422）：
 * Chrome 全流程未测项（欢迎跳过/open_url/search/extract/tabs/form/download）
 * + 9/12 UI 未出归因机制，纯逻辑 JVM 可测部分。
 *
 * 标注约定：
 *  - 无标注 = 现行正确行为的回归断言，修复时不得回退；
 *  - 原 [现状bug] 37 条已在 v0.4.17 修复并翻转（见 code-prep.md 标注）。
 * 采用方式：拷入下一版源码 tests/ 后与 422 全量一起跑（总数 422+本文件）。
 */
public class V058PrepTest {
    static int passed = 0, failed = 0;
    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static Node node(int idx, String cls, String id, String text, String desc,
                     boolean clickable) {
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
    static Node omni(String text) {
        Node o = node(1, "EditText", "url_bar", text, "", true);
        o.editable = true;
        return o;
    }
    static boolean throwsSearch(String engine) {
        try { BrowserSkill.searchUrl("x", engine); return false; }
        catch (Exception e) { return true; }
    }
    static boolean parseThrows(String json) {
        try { Action.parse(json); return false; } catch (Exception e) { return true; }
    }

    public static void main(String[] args) {
        // ============ Chrome 欢迎页跳过 ============
        // 精确匹配分支不要求 clickable：不可点的「跳过」标签也会被当跳过按钮返回，
        // clickNodeIndex 只能靠可点祖先/触摸兜底，点错/无反应时 openUrlAndJudge
        // 不查 cr 是否失败、循环 3 轮后只报笼统失败。
        // 精确匹配按 WELCOME_SKIP_TEXTS 词表序而非树序：高优先词的不可点标签
        // 仍可压过低优先词的真按钮；只有标签时也照样返回标签。
        Node welcomeLabel = tree(
                node(1, "TextView", "", "Welcome to Chrome", "", false),
                node(2, "TextView", "", "不使用账号", "", false),
                node(3, "Button", "", "跳过", "", true));
        check("欢迎跳过精确匹配要求 clickable（真按钮压过标签）",
                BrowserSkill.findWelcomeSkip(welcomeLabel).index == 3);
        // 含「登录」二字的跳过文案被 NEVER 表一票否决，哪怕语义是不登录
        check("isNeverAutoClick 不误杀「不使用账号，暂不登录」",
                !BrowserSkill.isNeverAutoClick("不使用账号，暂不登录")
                        && BrowserSkill.isNeverAutoClick("Sign in 登录"));
        check("欢迎跳过 contains 分支要求 clickable",
                BrowserSkill.findWelcomeSkip(tree(
                        node(1, "TextView", "", "Welcome to Chrome", "", false),
                        node(2, "TextView", "", "No thanks, continue", "", false))) == null);
        // 无跳过项的欢迎页靠末尾 fallback 仍判 WELCOME（前提：无 omnibox 域名）
        check("欢迎页无跳过项仍判 WELCOME",
                BrowserSkill.classify(tree(
                        node(1, "TextView", "", "Welcome to Chrome", "", false),
                        node(2, "Button", "", "Sign in", "", true)), "FirstRun").kind
                        == BrowserSkill.PageKind.WELCOME);
        // 欢迎+跳过优先于 WEB（omnibox 已有域名也不误判网页已打开）
        check("欢迎+跳过优先于 WEB",
                BrowserSkill.classify(tree(omni("example.com"),
                        node(2, "TextView", "", "Welcome to Chrome", "", false),
                        node(3, "Button", "", "No thanks", "", true)), "").kind
                        == BrowserSkill.PageKind.WELCOME);

        // ============ Chrome 页面分类遮蔽（open_url 判定证据） ============
        // WEB 判定（omnibox 有域名）在 SIGNIN/PERMISSION/TAB 之前且后三者要求
        // omnibox 为空：弹窗盖在网页上时一律判 WEB，openUrlAndJudge 直接报成功。
        check("权限弹窗盖网页判 PERMISSION_PROMPT",
                BrowserSkill.classify(tree(omni("example.com"),
                        node(2, "TextView", "", "example.com wants to use your location", "", false),
                        node(3, "Button", "", "Allow", "", true),
                        node(4, "Button", "", "Block", "", true)), "").kind
                        == BrowserSkill.PageKind.PERMISSION_PROMPT);
        check("登录提示盖网页判 SIGNIN_PROMPT",
                BrowserSkill.classify(tree(omni("example.com"),
                        node(2, "TextView", "", "Sign in to Chrome", "", false)), "").kind
                        == BrowserSkill.PageKind.SIGNIN_PROMPT);
        check("标签切换界面判 TAB_SWITCHER",
                BrowserSkill.classify(tree(omni("example.com"),
                        node(2, "ImageButton", "", "", "Switch or close tabs", true),
                        node(3, "TextView", "", "New tab", "", true),
                        node(4, "TextView", "", "Close tab", "", true),
                        node(5, "TextView", "", "example.com", "", false)), "").kind
                        == BrowserSkill.PageKind.TAB_SWITCHER);
        // 菜单判定要求 findOmnibox==null，但菜单是 popup 盖在工具栏上、
        // url_bar 节点仍在树里（文字为空）→ 判成 NTP 而非 MENU；
        // 且 popup window 本就不在 decorView 树内（见 code-prep 窗口遍历条）。
        check("菜单展开 url_bar 节点在树判 MENU",
                BrowserSkill.classify(tree(omni(""),
                        node(2, "TextView", "", "New tab", "", true),
                        node(3, "TextView", "", "History", "", true),
                        node(4, "TextView", "", "Settings", "", true)), "").kind
                        == BrowserSkill.PageKind.MENU);
        // DOWNLOAD_MARKERS 含裸 "Keep" 子串匹配：网页外壳文字含 Keep 即误判下载提示，
        // 且 openUrlAndJudge 对 DOWNLOAD_PROMPT 直接落到「已打开」成功文案。
        check("「Keep reading」不误判 DOWNLOAD_PROMPT",
                BrowserSkill.classify(tree(omni("example.com"),
                        node(2, "TextView", "", "Keep reading", "", false)), "").kind
                        == BrowserSkill.PageKind.WEB);
        check("错误页特征优先于 WEB",
                BrowserSkill.classify(tree(omni("nope.example"),
                        node(2, "TextView", "", "ERR_NAME_NOT_RESOLVED", "", false)), "").kind
                        == BrowserSkill.PageKind.ERROR_PAGE);
        // NTP：omnibox 占位文字在 desc（hint）里，omniboxText 会把它当当前 URL 返回，
        // 但含空格不像网址，分类仍落 NTP（回归锁：改 omniboxText 时勿破）。
        Node ntpOmni = node(1, "EditText", "url_bar", "", "Search or type URL", true);
        ntpOmni.editable = true;
        check("NTP 占位 desc 不误判 WEB",
                BrowserSkill.classify(tree(ntpOmni), "").kind == BrowserSkill.PageKind.NTP);
        // omnibox 定位：id 子串匹配，url_bar_title 之类标题节点也会被当 omnibox
        check("findOmnibox id 精确匹配不误认 url_bar_title",
                BrowserSkill.findOmnibox(tree(
                        node(5, "TextView", "url_bar_title", "example.com", "", false))) == null);
        check("findOmnibox bounds 全 0 的 url_bar 可识别（稀疏树）",
                BrowserSkill.findOmnibox(tree(
                        node(7, "EditText", "url_bar", "example.com", "", true))).index == 7);

        // ============ open_url / web_search 网址判定 ============
        check("localhostevil.com 不当 localhost（https 域名）",
                "https://localhostevil.com".equals(BrowserSkill.normalizeUrl("localhostevil.com"))
                        && BrowserSkill.hostMatches("example.com", "https://example.com/x")
                        && !BrowserSkill.hostMatches("evil-example.com", "https://example.com/x"));
        check("999.1.1.1 不是合法 IP 网址",
                BrowserSkill.normalizeUrl("999.1.1.1") == null);
        check("尾点域名 example.com. 不是网址（走搜索）",
                BrowserSkill.normalizeUrl("example.com.") == null);
        check("chrome://settings 不是网址（open_url 打不开内部页）",
                BrowserSkill.normalizeUrl("chrome://settings") == null);
        check("searchUrl baidu 编码",
                BrowserSkill.searchUrl("手机 价格&x", "baidu")
                        .startsWith("https://www.baidu.com/s?wd=")
                        && BrowserSkill.searchUrl("手机 价格&x", "baidu").contains("%26"));
        check("searchUrl 未知引擎报错不静默落 google",
                throwsSearch("yandex"));
        check("searchUrl ddg 别名",
                BrowserSkill.searchUrl("x", "ddg").contains("duckduckgo.com"));

        // ============ Action 目录与执行面不一致（tabs/form/download） ============
        // BrowserSkill.catalog 宣传 tabs/click_link/fill_form/download/find，
        // 但 Action.TYPES 与 GuestBridge.execute 都没有这些动作，模型照目录发必抛。
        check("catalog tabs 动作可解析执行",
                BrowserSkill.catalog().containsKey("tabs")
                        && !parseThrows("{\"action\":\"tabs\"}"));
        check("catalog download 动作可解析且恒危险",
                BrowserSkill.catalog().containsKey("download")
                        && Action.parse("{\"action\":\"download\"}").isDangerous(""));
        check("catalog fill_form 动作可解析（带 index）",
                BrowserSkill.catalog().containsKey("fill_form")
                        && !parseThrows("{\"action\":\"fill_form\",\"index\":2,\"text\":\"x\"}"));
        check("input 只有 text 无 index/id 校验拒绝",
                parseThrows("{\"action\":\"input\",\"text\":\"hello\"}"));
        check("open_url uri 缺省取 text",
                "example.com".equals(Action.parse(
                        "{\"action\":\"open_url\",\"text\":\"example.com\"}").uri));
        // 危险词表不含提交/下载确认：catalog 声称「提交/下载需确认」实际不触发确认
        check("点击「提交」判危险",
                Action.parse("{\"action\":\"click\",\"text\":\"提交\"}").isDangerous("提交"));
        check("点击「仍然下载/Keep」判危险",
                Action.parse("{\"action\":\"click\",\"text\":\"仍然下载\"}").isDangerous("仍然下载")
                        && Action.parse("{\"action\":\"click\",\"text\":\"Keep\"}").isDangerous("Keep"));
        check("点击「发送」判危险（回归）",
                Action.parse("{\"action\":\"click\",\"text\":\"发送\"}").isDangerous("发送"));

        // ============ extract 结构化提取 ============
        BrowserSkill.Extract ex1 = BrowserSkill.extractHtml(
                "<html><body><a href=\"mailto:a@b.com\">邮件</a>"
                        + "<a href=\"tel:123\">电话</a>"
                        + "<a href=unquoted.html>无引号</a>"
                        + "<a href=\"//other.com/x\">协议相对</a></body></html>",
                "https://example.com/dir/page");
        // 无显式 scheme 过滤表，靠 resolveHref 是否抛 UnknownProtocol 顺带过滤：
        // JVM 上 mailto 有 URL handler 被收进链接表（open_url 打不开）、tel 被过滤；
        // Android libcore 的 handler 集可能不同，行为随平台漂移。
        check("extract 链接显式过滤 mailto/tel",
                ex1.links.stream().noneMatch(l -> l.href.startsWith("mailto:"))
                        && ex1.links.stream().noneMatch(l -> l.href.startsWith("tel:")));
        check("extract 收无引号 href",
                ex1.links.stream().anyMatch(l -> l.href.contains("unquoted")));
        check("extract 协议相对 href 按 base scheme 绝对化",
                ex1.links.stream().anyMatch(l -> l.href.equals("https://other.com/x")));
        BrowserSkill.Extract ex2 = BrowserSkill.extractHtml(
                "<html><head><base href=\"https://cdn.example/sub/\"></head>"
                        + "<body><a href=\"a.html\">A</a></body></html>",
                "https://example.com/dir/page");
        check("extract 尊重 <base href>",
                ex2.links.size() == 1
                        && ex2.links.get(0).href.equals("https://cdn.example/sub/a.html"));
        check("decodeEntities 解数值实体、&amp;lt; 不双重解码",
                !BrowserSkill.decodeEntities("&#8220;hi&#8221;").contains("&#8220;")
                        && BrowserSkill.decodeEntities("&amp;lt;").equals("&lt;"));
        BrowserSkill.Extract ex3 = BrowserSkill.extractHtml(
                "<html><head><meta content=\"OG描述\" property=\"og:description\"></head>"
                        + "<body><h4>四级</h4><h1>一</h1><h1>一</h1></body></html>",
                "https://example.com/");
        check("extract og:description 反序属性可读、h4 不收、h1 去重",
                "OG描述".equals(ex3.description) && ex3.headings.size() == 1);

        // ============ form 表单字段 ============
        Node formTree = tree(omni("example.com"),
                node(2, "EditText", "username", "", "用户名", true),
                node(3, "EditText", "password", "", "密码", true),
                node(4, "EditText", "disabled_field", "", "", true));
        formTree.children.get(1).editable = true;
        formTree.children.get(2).editable = true;
        formTree.children.get(3).editable = true;
        formTree.children.get(3).enabled = false;
        check("formFields 排除 omnibox/禁用/密码框",
                BrowserSkill.formFields(formTree).size() == 1);
        Node hidden = node(9, "EditText", "hidden_field", "", "", true);
        hidden.editable = true; hidden.visible = false;
        check("formFields 排除不可见字段（回归）",
                BrowserSkill.formFields(tree(hidden)).isEmpty());

        // ============ 9/12 UI 归因：SnapshotDiag ============
        // 「注册超时」先命中 socket 超时分支（t.contains 超时），
        // CONNECT_FAIL 分支里的「注册超时」是死代码——BOSS/闲鱼注册超时
        // 因此被报成 socket 超时/freezer 嫌疑（桌面角标实证）。
        check("注册超时分类 CONNECT_FAIL（非 freezer）",
                SnapshotDiag.classifyNoReturn(
                        "自动启动 com.hpbr.bosszhipin 后等待 Agent 服务注册超时（等待 25292ms）",
                        -1, "").kind == SnapshotDiag.NoReturnKind.CONNECT_FAIL);
        check("connection refused 分类 CONNECT_FAIL（回归）",
                SnapshotDiag.classifyNoReturn("Connection refused", -1, "").kind
                        == SnapshotDiag.NoReturnKind.CONNECT_FAIL);
        check("EOF 分类 PROCESS_DIED（回归）",
                SnapshotDiag.classifyNoReturn("客人进程无响应", -1, "").kind
                        == SnapshotDiag.NoReturnKind.PROCESS_DIED);
        check("空错误分类 EMPTY_RESULT（回归）",
                SnapshotDiag.classifyNoReturn("", -1, "").kind
                        == SnapshotDiag.NoReturnKind.EMPTY_RESULT);
        // 攻坚区分：crashKind=FROZEN/APP 不映射，落待归因（freezer 证据被丢）
        check("classifyUiBlock 映射 FROZEN/APP 崩溃类别",
                SnapshotDiag.classifyUiBlock("EMPTY_TREE", "FROZEN", false, true).kind
                        == SnapshotDiag.UiBlockKind.APP
                        && SnapshotDiag.classifyUiBlock("EMPTY_TREE", "APP", false, true).kind
                        == SnapshotDiag.UiBlockKind.APP);
        check("classifyUiBlock ARM-only+空树=转译嫌疑未证实（回归）",
                SnapshotDiag.classifyUiBlock("EMPTY_TREE", "", true, true).kind
                        == SnapshotDiag.UiBlockKind.TRANSLATION);
        check("classifyUiBlock 无 ARM 证据=待归因（回归，不冒充）",
                SnapshotDiag.classifyUiBlock("EMPTY_TREE", "", false, true).kind
                        == SnapshotDiag.UiBlockKind.UNKNOWN);

        // ============ 9/12 UI 归因：GuestState 单槽覆盖 ABI 形态 ============
        // uiBlockNote 靠 GuestState TRANSLATED/ABI_WARN 推 armOnly，但 recordUiState
        // 把同一槽位覆写为 UI_BLANK——第一次 snapshot 后 ABI 形态证据即丢失，
        // 第二次归因从「转译嫌疑」翻成「待归因」。桌面实证：已 snapshot 过的
        // 知乎/美团/京东/高德/网易云/BOSS/闲鱼角标全是 UI 不出，未测的
        // 小红书/B站/微博/抖音还保留转译/ABI 角标。
        Map<String, GuestState.Entry> states = new LinkedHashMap<>();
        GuestState.put(states, "com.xingin.xhs", GuestState.State.TRANSLATED, "TRANSLATED", 1);
        GuestState.put(states, "com.xingin.xhs", GuestState.State.UI_BLANK, "控件无返回", 2);
        check("GuestState 双槽：UI_BLANK 不覆写 TRANSLATED ABI 形态",
                states.get("com.xingin.xhs").state == GuestState.State.UI_BLANK
                        && states.get("com.xingin.xhs").abi == GuestState.State.TRANSLATED
                        && GuestState.encode(states).contains("TRANSLATED")
                        && GuestState.decode(GuestState.encode(states))
                                .get("com.xingin.xhs").abi == GuestState.State.TRANSLATED);
        check("BITNESS_MISMATCH 落 BITNESS 位宽终局",
                GuestState.fromInstallResult("装入完成（ABI 警告 BITNESS_MISMATCH：只有 armeabi-v7a）")
                        == GuestState.State.BITNESS);

        // ============ 9/12 UI 归因：UiDiag Activity 语义未用 ============
        check("CpuArchErrorActivity 判架构终局（高德）",
                UiDiag.assess("com.autonavi.minimap.CpuArchErrorActivity", 5, 1,
                        Arrays.asList(""), Collections.emptyList(), 100).kind
                        == UiDiag.Kind.ARCH_ERROR);
        check("PrivacyActivity 判隐私页（京东）",
                UiDiag.assess("com.jingdong.app.mall.PrivacyActivity", 5, 2,
                        Arrays.asList("京东"), Collections.emptyList(), 100).kind
                        == UiDiag.Kind.PRIVACY_PAGE);
        check("隐私弹窗富页面+不同意仍判隐私（回归）",
                UiDiag.assess("MainActivity", 100, 50,
                        Arrays.asList("隐私政策", "同意", "不同意"),
                        Collections.emptyList(), 100).kind == UiDiag.Kind.PRIVACY_DIALOG);
        check("自绘层+丰富控件判 OK（回归）",
                UiDiag.assess("MainActivity", 100, 25, Arrays.asList("首页"),
                        Arrays.asList("opaque-surface(SurfaceView)"), 100).kind
                        == UiDiag.Kind.OK);
        check("心跳停滞>12s 富树也判 ANR 嫌疑（回归）",
                UiDiag.assess("MainActivity", 400, 200, Arrays.asList("首页"),
                        Collections.emptyList(), 46000).kind == UiDiag.Kind.ANR_SUSPECT);
        check("shouldWaitFirstFrame 隐私/自绘/ANR 不等、预算到不等（回归）",
                !UiDiag.shouldWaitFirstFrame(UiDiag.Kind.PRIVACY_DIALOG, 0, 4200)
                        && !UiDiag.shouldWaitFirstFrame(UiDiag.Kind.NO_ACTIVITY, 4200, 4200)
                        && UiDiag.shouldWaitFirstFrame(UiDiag.Kind.NO_ACTIVITY, 0, 4200));
        // interesting 只数 id 也算有信息量：启动页一堆带 id 容器即可凑过稀疏阈值
        Node idOnly = node(3, "FrameLayout", "splash_container", "", "", false);
        check("只有 id 的容器不算 interesting",
                !idOnly.interesting());

        // ============ 9/12 UI 归因：CrashClassify ============
        check("SIGTRAP(signal 5) 判 App 崩溃（Chrome 形态）",
                CrashClassify.classify("Fatal signal 5 (SIGTRAP), code 128").kind
                        == CrashClassify.Kind.APP
                        && CrashClassify.classify("blackbox error UnsatisfiedLinkError").kind
                                == CrashClassify.Kind.APP_NATIVE_LOAD);
        check("libndk_translation+signal 判转译（回归）",
                CrashClassify.classify("libndk_translation Fatal signal 11").kind
                        == CrashClassify.Kind.TRANSLATION);
        check("UnsatisfiedLinkError 判 native 加载失败（回归，B站位宽形态）",
                CrashClassify.classify("UnsatisfiedLinkError: dlopen failed").kind
                        == CrashClassify.Kind.APP_NATIVE_LOAD);

        // ============ 多进程选进程（美团 :PinProcess 形态） ============
        check("pingScore 主进程+Activity=150 子进程+Activity=110（回归）",
                GuestHeal.pingScore("com.sankuai.meituan", "com.sankuai.meituan",
                        "com.sankuai.meituan") == 150
                        && GuestHeal.pingScore("com.sankuai.meituan", "com.sankuai.meituan",
                        "com.sankuai.meituan:PinProcess") == 110
                        && GuestHeal.pingScore("com.sankuai.meituan", "",
                        "com.sankuai.meituan:PinProcess") == 10);
        check("acceptPing 子进程无 Activity 也接受（美团抢答入口）",
                GuestHeal.acceptPing("com.sankuai.meituan", "com.sankuai.meituan", "",
                        "", "com.sankuai.meituan:PinProcess",
                        "com.lucian.agentcontainer") != null);
        // 候选上限 4：4 条过期精确条目（死 pid socket）可把新鲜条目挤出候选
        List<GuestHeal.Entry> entries = new ArrayList<>();
        long now = 1_000_000_000L;
        for (int i = 0; i < 4; i++) {
            GuestHeal.Entry e = new GuestHeal.Entry();
            e.pid = 100 + i; e.socket = "agentcontainer-agent-" + (100 + i);
            e.process = "com.taobao.idlefish"; e.guestPackage = "com.taobao.idlefish";
            e.ts = now - 60_000; // 过期（>fresh 15s）但 <10min，仍是候选
            entries.add(e);
        }
        GuestHeal.Entry fresh = new GuestHeal.Entry();
        fresh.pid = 999; fresh.socket = "agentcontainer-agent-999";
        fresh.process = "com.taobao.idlefish:push"; fresh.guestPackage = "com.taobao.idlefish";
        fresh.ts = now;
        entries.add(fresh);
        List<GuestHeal.Entry> cands = GuestHeal.matchCandidates(
                entries, "com.taobao.idlefish", "com.lucian.agentcontainer", now, 15000);
        check("matchCandidates 新鲜精确条目排在过期之前（回归）",
                cands.size() == 4 && cands.get(0).pid == 999);

        // ============ Activity 选择（残留页/多 Activity 栈） ============
        check("chooseActivityIndex 跳过 paused 选 resumed（回归）",
                GuestHeal.chooseActivityIndex(
                        new String[]{"com.zhihu.android", "com.zhihu.android"},
                        new boolean[]{true, false}, new boolean[]{false, false},
                        new boolean[]{false, false},
                        "com.zhihu.android", "com.lucian.agentcontainer") == 1);
        check("chooseActivityIndex 全 paused 时取第一个",
                GuestHeal.chooseActivityIndex(
                        new String[]{"com.zhihu.android", "com.zhihu.android"},
                        new boolean[]{true, true}, new boolean[]{false, false},
                        new boolean[]{false, false},
                        "com.zhihu.android", "com.lucian.agentcontainer") == 0);
        check("guest 未知（=宿主）时不选残留他 guest Activity",
                GuestHeal.chooseActivityIndex(
                        new String[]{"com.taobao.taobao"},
                        new boolean[]{false}, new boolean[]{false},
                        new boolean[]{false},
                        "com.lucian.agentcontainer", "com.lucian.agentcontainer") == -1);

        // ============ freezer / 适配表覆盖 ============
        check("FreezerLogic ping 通+主线程停滞=MAIN_BLOCKED 非冻结（回归）",
                FreezerLogic.assess(true, 0, true, 46000).kind
                        == FreezerLogic.Kind.MAIN_BLOCKED);
        check("FreezerLogic 无条目=NO_ENTRY 需拉起（回归）",
                FreezerLogic.assess(false, -1, false, -1).kind == FreezerLogic.Kind.NO_ENTRY);
        // 12 App 里美团/京东/高德/网易云/BOSS/闲鱼无适配表：
        // snapshotHint 恒空、登录墙不检测、/打开 名称解析只靠桌面 label。
        check("美团/京东/高德/网易云/BOSS/闲鱼/微信有 AppAdapters 适配表",
                AppAdapters.forPackage("com.sankuai.meituan") != null
                        && AppAdapters.forPackage("com.jingdong.app.mall") != null
                        && AppAdapters.forPackage("com.autonavi.minimap") != null
                        && AppAdapters.forPackage("com.netease.cloudmusic") != null
                        && AppAdapters.forPackage("com.hpbr.bosszhipin") != null
                        && AppAdapters.forPackage("com.taobao.idlefish") != null
                        && AppAdapters.forPackage("com.tencent.mm") != null);
        // Node 查找不查 visible：隐藏控件可被 click text 命中
        Node hiddenBtn = node(4, "Button", "", "同意", "", true);
        hiddenBtn.visible = false;
        check("findByText 不命中不可见控件",
                tree(hiddenBtn).findByText("同意") == null);

        check("freezer 超长停滞判陈旧非冻结",
                FreezerLogic.assess(true, 27_815_000L, false, -1).kind == FreezerLogic.Kind.DEAD_STALE);
        check("freezer 60s 仍疑似冻结",
                FreezerLogic.assess(true, 60_000L, false, -1).kind == FreezerLogic.Kind.FROZEN_SUSPECT);

        // ============ 克隆选择器 / 无 Chrome 自动装（并入项） ============
        // 装入/下载/克隆不在危险词表：Agent 自动装 Chrome 若走 click/input
        // 文案路径不会触发手机端确认，必须新增动作类型并恒判危险。
        check("安装/下载/克隆文案判危险",
                Action.containsDangerWord("安装 Chrome")
                        && Action.containsDangerWord("下载 APK")
                        && Action.containsDangerWord("克隆所选"));
        check("install_apk/download_apk 动作可解析且恒危险",
                Action.parse("{\"action\":\"install_apk\",\"uri\":\"https://example.com/chrome.apk\"}").isDangerous("")
                        && Action.parse("{\"action\":\"download_apk\",\"uri\":\"https://example.com/chrome.apk\"}").isDangerous(""));
        check("无 Chrome 三态判定+官方校验门+克隆选择决策",
                BrowserSkill.pickBrowser(Arrays.asList("com.taobao.taobao")) == null
                        && com.lucian.agentcontainer.harness.BrowserProvision.decide(
                                Arrays.asList("com.taobao.taobao"),
                                Arrays.asList("com.android.chrome"))
                            == com.lucian.agentcontainer.harness.BrowserProvision.State.HOST_CLONE
                        && com.lucian.agentcontainer.harness.BrowserProvision.decide(
                                Collections.emptyList(), Collections.emptyList())
                            == com.lucian.agentcontainer.harness.BrowserProvision.State.HOST_MISSING
                        && !com.lucian.agentcontainer.harness.BrowserProvision.verify(
                                com.lucian.agentcontainer.harness.BrowserProvision.findKnown("微信"),
                                "https://evil.example/weixin.apk", "com.tencent.mm",
                                "abc", "", 1000).ok
                        && com.lucian.agentcontainer.harness.BrowserProvision.verify(
                                com.lucian.agentcontainer.harness.BrowserProvision.findKnown("微信"),
                                "https://dldir1.qq.com/weixin.apk", "com.tencent.mm",
                                "abc", "", 1000).ok
                        && com.lucian.agentcontainer.harness.ClonePickerLogic.decide(
                                com.lucian.agentcontainer.harness.ClonePickerLogic.buildRows(
                                        Arrays.asList("微信"), Arrays.asList("com.tencent.mm"),
                                        Collections.emptySet(), Collections.emptySet())).kind
                            == com.lucian.agentcontainer.harness.ClonePickerLogic.DecisionKind.NO_SELECTION);
        // 克隆重试判定只认 INSTALL_FAILED/HOST_GONE 状态槽；装入失败文案
        // 必须含「装入失败/克隆失败」才落该状态，否则选择器里不可重试。
        check("fromInstallResult 装入失败落 INSTALL_FAILED（克隆可重试前提）",
                GuestState.fromInstallResult("装入失败：引擎拒绝")
                        == GuestState.State.INSTALL_FAILED
                        && GuestState.fromInstallResult("克隆失败：宿主包不可读")
                        == GuestState.State.INSTALL_FAILED);
        check("不含成功词的装入文案落 INSTALL_FAILED（可重试）",
                GuestState.fromInstallResult("引擎无返回") == GuestState.State.INSTALL_FAILED);

        System.out.println("V058PrepTest passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }
}
