import com.lucian.agentcontainer.harness.*;
import java.io.File;
import java.nio.file.Files;
import java.util.*;

/** v0.4 harness 纯逻辑测试：多会话/布局/脚本/工作区/Markdown/搜索解析/地址归一化。 */
public class HarnessTest {
    static int passed = 0, failed = 0;
    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }
    static SessionLogic.Session sess(long id, String title, boolean pinned, long updated) {
        SessionLogic.Session s = new SessionLogic.Session();
        s.id = id; s.title = title; s.pinned = pinned; s.updatedAt = updated;
        return s;
    }
    public static void main(String[] args) throws Exception {
        // 多会话排序/搜索/标题
        List<SessionLogic.Session> sorted = SessionLogic.sort(Arrays.asList(
                sess(1, "记账", false, 100), sess(2, "周报", true, 50), sess(3, "调研", false, 200)));
        check("pinned first", sorted.get(0).id == 2);
        check("recent desc", sorted.get(1).id == 3 && sorted.get(2).id == 1);
        check("search hit", SessionLogic.search(sorted, "周").size() == 1);
        check("search empty all", SessionLogic.search(sorted, "").size() == 3);
        check("title from first sentence", SessionLogic.titleFrom("帮我记一笔午餐35元。还有别的").contains("记一笔"));
        check("title truncates", SessionLogic.titleFrom("这是一个非常非常非常非常非常非常非常非常长的第一句话啊啊啊").length() <= 26);

        // 历史压缩
        List<String> hist = new ArrayList<>();
        for (int i = 0; i < 40; i++) hist.add("user: 第" + i + "条消息内容填充填充填充");
        String compressed = SessionLogic.compressHistory(hist, 2000);
        check("compress keeps recent", compressed.contains("第39条"));
        check("compress bounded", compressed.length() <= 2600);

        // 桌面布局
        SessionLogic.Layout layout = new SessionLogic.Layout();
        layout.syncInstalled(Arrays.asList("a.app", "b.app", "c.app"));
        check("layout adds installed", layout.items.size() == 3);
        layout.move(2, 0);
        check("layout move", layout.items.get(0).equals("c.app"));
        check("drop into folder", layout.dropIntoFolder("a.app", "b.app"));
        check("folder contains", layout.containsPkg("a.app") && layout.items.stream().anyMatch(SessionLogic.Layout::isFolder));
        layout.toDock("c.app");
        check("to dock", layout.dock.contains("c.app") && !layout.items.contains("c.app"));
        layout.syncInstalled(Arrays.asList("b.app", "c.app"));
        check("uninstall cleaned", !layout.containsPkg("a.app"));
        SessionLogic.Layout l2 = new SessionLogic.Layout();
        l2.syncInstalled(Arrays.asList("1", "2", "3", "4", "5"));
        for (String p : Arrays.asList("1", "2", "3", "4", "5")) l2.toDock(p);
        check("dock cap 4", l2.dock.size() == 4);

        // 受限脚本
        check("script arith", ScriptEngine.run("x=3*7; print(x)").contains("21"));
        check("script string fn", ScriptEngine.run("print(upper('ab'))").contains("AB"));
        check("script compare", ScriptEngine.run("print(1<2)").toLowerCase().contains("true"));
        boolean threw = false;
        try { ScriptEngine.run("print(unknownFn(1))"); } catch (Exception e) { threw = true; }
        check("script rejects unknown", threw);

        // 工作区越界防护
        File tmp = Files.createTempDirectory("ws-test").toFile();
        Workspace ws = new Workspace(tmp);
        ws.write("notes/a.txt", "hello", false);
        check("workspace read", ws.read("notes/a.txt").contains("hello"));
        check("workspace list", ws.list("").contains("notes"));
        boolean escaped = false;
        try { ws.read("../secret.txt"); } catch (Exception e) { escaped = true; }
        check("workspace escape blocked", escaped || ws.read("../secret.txt").startsWith("失败"));
        ws.write("notes/a.txt", " world", true);
        check("workspace append", ws.read("notes/a.txt").contains("hello world"));
        ws.delete("notes/a.txt");
        check("workspace delete", !new File(tmp, "notes/a.txt").exists());

        // Markdown
        List<Markdown.Block> blocks = Markdown.parse("# 标题\n正文 **粗**\n- 一项\n```java\nint x=1;\n```\n| A | B |\n|---|---|\n| 1 | 2 |");
        check("md h1", blocks.stream().anyMatch(b -> b.type.equals("h1")));
        check("md code lang", blocks.stream().anyMatch(b -> b.type.equals("code") && b.lang.equals("java")));
        check("md table", blocks.stream().anyMatch(b -> b.type.equals("table")));
        check("md strip inline", Markdown.stripInline("**粗** `码`").equals("粗 码"));

        // 搜索解析与网页正文
        String sr = WebTools.formatSearchResults(
                "{\"results\":[{\"title\":\"标题一\",\"url\":\"https://example.com/1\",\"snippet\":\"摘要\"}]}", "q");
        check("search parse", sr.contains("标题一") && sr.contains("example.com"));
        String txt = WebTools.htmlToText("<html><script>bad()</script><body><p>正文&amp;内容</p></body></html>");
        check("html to text", txt.contains("正文&内容") && !txt.contains("bad"));

        // 模型地址归一化
        check("url v1 strip", ModelUrl.normalizeBase("https://api.openai.com/v1")[0].equals("https://api.openai.com"));
        check("url custom prefix", ModelUrl.normalizeBase("https://x.example/api/v1/")[0].equals("https://x.example/api"));
        check("url full endpoint", ModelUrl.normalizeBase("https://x.example/v1/chat/completions")[0].equals("https://x.example"));
        check("url default", ModelUrl.normalizeBase("")[0].equals("https://api.openai.com"));
        check("url path", ModelUrl.normalizeBase("https://x.example/v1")[1].equals("v1/chat/completions"));
        // v0.4.2 预设模型配置：未配置填新默认，v0.4.1 旧预设无 Key 换新，已有配置不覆盖
        check("preset url", ModelDefaults.DEFAULT_BASE_URL.equals("https://token-plan.maas.qianwenaiapi.com/compatible-mode/v1"));
        check("preset model", ModelDefaults.DEFAULT_MODEL.equals("deepseek-v4.1-flash"));
        String[] f1 = ModelDefaults.apply("", "", false);
        check("preset fills empty", f1[0].equals(ModelDefaults.DEFAULT_BASE_URL) && f1[1].equals(ModelDefaults.DEFAULT_MODEL));
        String[] f2 = ModelDefaults.apply(null, null, false);
        check("preset fills null", f2[0].equals(ModelDefaults.DEFAULT_BASE_URL) && f2[1].equals(ModelDefaults.DEFAULT_MODEL));
        String[] f3 = ModelDefaults.apply("  ", " ", false);
        check("preset fills blank", f3[0].equals(ModelDefaults.DEFAULT_BASE_URL) && f3[1].equals(ModelDefaults.DEFAULT_MODEL));
        String[] f4 = ModelDefaults.apply("https://api.openai.com/v1", "gpt-4o-mini", false);
        check("preset replaces untouched legacy", f4[0].equals(ModelDefaults.DEFAULT_BASE_URL) && f4[1].equals(ModelDefaults.DEFAULT_MODEL));
        String[] f5 = ModelDefaults.apply("https://api.openai.com/v1", "gpt-4o-mini", true);
        check("preset keeps legacy when key set", f5[0].equals("https://api.openai.com/v1") && f5[1].equals("gpt-4o-mini"));
        String[] f6 = ModelDefaults.apply("https://custom.example/v1", "my-model", false);
        check("preset keeps custom no key", f6[0].equals("https://custom.example/v1") && f6[1].equals("my-model"));
        String[] f7 = ModelDefaults.apply("https://custom.example/v1", "my-model", true);
        check("preset keeps custom with key", f7[0].equals("https://custom.example/v1") && f7[1].equals("my-model"));
        String[] f8 = ModelDefaults.apply("https://custom.example/v1", "", true);
        check("preset fills only empty model", f8[0].equals("https://custom.example/v1") && f8[1].equals(ModelDefaults.DEFAULT_MODEL));
        String[] f9 = ModelDefaults.apply("", "my-model", true);
        check("preset fills only empty url", f9[0].equals(ModelDefaults.DEFAULT_BASE_URL) && f9[1].equals("my-model"));
        // v0.4.1 旧预设地址：无 Key 自动换新，有 Key 保留
        String[] g1 = ModelDefaults.apply("https://cn-beijing.maas.qianwenaiapi.com/compatible-mode/v1", "deepseek-v4.1-flash", false);
        check("prev preset no key migrates", g1[0].equals(ModelDefaults.DEFAULT_BASE_URL) && g1[1].equals("deepseek-v4.1-flash"));
        String[] g2 = ModelDefaults.apply("https://cn-beijing.maas.qianwenaiapi.com/compatible-mode/v1/", "deepseek-v4.1-flash", false);
        check("prev preset trailing slash migrates", g2[0].equals(ModelDefaults.DEFAULT_BASE_URL));
        String[] g3 = ModelDefaults.apply("https://cn-beijing.maas.qianwenaiapi.com/compatible-mode/v1", "deepseek-v4.1-flash", true);
        check("prev preset with key kept", g3[0].equals("https://cn-beijing.maas.qianwenaiapi.com/compatible-mode/v1") && g3[1].equals("deepseek-v4.1-flash"));
        String[] g4 = ModelDefaults.apply("https://cn-beijing.maas.qianwenaiapi.com/compatible-mode/v1", "my-model", false);
        check("prev preset url migrates custom model kept", g4[0].equals(ModelDefaults.DEFAULT_BASE_URL) && g4[1].equals("my-model"));
        // 预设地址经 Koog 归一化后拼出正确的 chat/completions 路径
        String[] nb = ModelUrl.normalizeBase(ModelDefaults.DEFAULT_BASE_URL);
        check("preset koog base", nb[0].equals("https://token-plan.maas.qianwenaiapi.com/compatible-mode") && nb[1].equals("v1/chat/completions"));

        // v0.4.3 Koog 失败兜底决策：已执行工具不重跑；有目标走 guest 循环；纯聊天直连
        check("fallback guest when target no tool", SessionLogic.fallbackMode(true, 0).equals("guest"));
        check("fallback chat when no target no tool", SessionLogic.fallbackMode(false, 0).equals("chat"));
        check("fallback none after tool guest", SessionLogic.fallbackMode(true, 1).equals("none"));
        check("fallback none after tool chat", SessionLogic.fallbackMode(false, 3).equals("none"));

        System.out.println("HarnessTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
