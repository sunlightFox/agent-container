import com.lucian.agentcontainer.agent.*;
import java.util.*;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/** v0.3 Agent 纯逻辑测试：fake 模型 + fake 控件树跑多步指令。 */
public class AgentCoreTest {
    static int passed = 0, failed = 0;
    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static Node sampleTree() {
        Node root = new Node(); root.index = 0; root.cls = "FrameLayout"; root.bounds = new int[]{0,0,1080,2400};
        Node title = new Node(); title.index = 1; title.cls = "TextView"; title.text = "Moect记账"; title.id = "title";
        Node add = new Node(); add.index = 2; add.cls = "Button"; add.text = "新增一笔"; add.id = "btn_add";
        add.clickable = true; add.bounds = new int[]{800,2000,1040,2140};
        Node amount = new Node(); amount.index = 3; amount.cls = "EditText"; amount.id = "et_amount";
        amount.editable = true; amount.clickable = true;
        Node send = new Node(); send.index = 4; send.cls = "Button"; send.text = "发送"; send.clickable = true;
        root.children.addAll(Arrays.asList(title, add, amount, send));
        return root;
    }

    public static void main(String[] args) throws Exception {
        // 控件树序列化与查找
        Node tree = sampleTree();
        String prompt = tree.toPromptText(200);
        check("tree prompt contains clickable", prompt.contains("#2") && prompt.contains("新增一笔") && prompt.contains("[可点]"));
        check("tree prompt contains editable", prompt.contains("[可输入]"));
        check("findByIndex", tree.findByIndex(3) != null && "et_amount".equals(tree.findByIndex(3).id));
        check("findByText", tree.findByText("新增一笔") != null && tree.findByText("新增一笔").index == 2);
        check("findById", tree.findById("btn_add") != null);
        Node round = Node.fromJson(Json.castMap(Json.parse(Json.write(tree.toJson()))));
        check("tree json roundtrip", round.children.size() == 4 && "发送".equals(round.children.get(3).text));

        // JSON 动作解析容错
        Action a1 = Action.parse("好的，这是动作：```json\n{\"action\":\"click\",\"index\":2,\"reason\":\"点新增\"}\n```");
        check("parse click in markdown", "click".equals(a1.type) && a1.index == 2);
        Action a2 = Action.parse("{\"action\":\"input\",\"index\":3,\"text\":\"35\"}");
        check("parse input", "35".equals(a2.text));
        Action a3 = Action.parse("{\"action\":\"call_provider\",\"op\":\"query\",\"uri\":\"content://com.lucian.bookkeeping/records\"}");
        check("parse provider query", "query".equals(a3.op));
        boolean threw = false;
        try { Action.parse("{\"action\":\"explode\"}"); } catch (Exception e) { threw = true; }
        check("parse rejects unknown action", threw);
        threw = false;
        try { Action.parse("{\"action\":\"read_guest_file\",\"path\":\"../etc/passwd\"}"); } catch (Exception e) { threw = true; }
        check("parse rejects path traversal", threw);

        // 危险动作拦截
        check("danger click send", Action.parse("{\"action\":\"click\",\"index\":4}").isDangerous("发送"));
        check("safe click add", !Action.parse("{\"action\":\"click\",\"index\":2}").isDangerous("新增一笔"));
        check("danger provider delete", Action.parse("{\"action\":\"call_provider\",\"op\":\"delete\",\"uri\":\"content://x/y\"}").isDangerous(""));
        check("safe provider query", !a3.isDangerous(""));
        check("danger grant", Action.parse("{\"action\":\"grant_permission\",\"permission\":\"android.permission.CAMERA\"}").isDangerous(""));

        // 配置掩码与加密
        check("mask", "sk******yz".equals(CryptoBox.mask("sk-1234567890yz")));
        check("mask empty", CryptoBox.mask("").contains("未配置"));
        KeyGenerator kg = KeyGenerator.getInstance("AES"); kg.init(256);
        SecretKey key = kg.generateKey();
        String enc = CryptoBox.encrypt(key, "sk-secret-value");
        check("crypto roundtrip", "sk-secret-value".equals(CryptoBox.decrypt(key, enc)) && !enc.contains("secret"));

        // 规划循环：fake 模型多步 打开→进页→输入→返回→完成
        List<String> script = new ArrayList<>(Arrays.asList(
            "{\"action\":\"open_app\"}",
            "{\"action\":\"open_page\",\"page\":\"com.lucian.guestdemo.DetailActivity\"}",
            "{\"action\":\"input\",\"index\":3,\"text\":\"35\"}",
            "{\"action\":\"back\"}",
            "{\"action\":\"finish\",\"summary\":\"已新增午餐支出 35 元\"}"));
        List<String> executed = new ArrayList<>();
        List<String> logs = new ArrayList<>();
        AgentLoop loop = new AgentLoop(
            promptText -> {
                check("prompt has tree", promptText.contains("控件树"));
                return script.remove(0);
            },
            new AgentLoop.Controller() {
                public String snapshot() { return sampleTree().toPromptText(200); }
                public String execute(Action act) { executed.add(act.type); return "已执行 " + act.type; }
            },
            (act, target) -> true,
            logs::add,
            fastConfig());
        AgentLoop.Outcome out = loop.run("新增一笔午餐支出 35 元", "com.lucian.bookkeeping", "页面 com.lucian.guestdemo.DetailActivity");
        check("loop finished", out == AgentLoop.Outcome.FINISHED);
        check("loop executed sequence", executed.equals(Arrays.asList("open_app", "open_page", "input", "back")));
        check("loop logs visible", logs.stream().anyMatch(l -> l.contains("第1步动作")));

        // 危险动作被拒绝则停
        List<String> script2 = new ArrayList<>(Arrays.asList("{\"action\":\"click\",\"index\":4}"));
        AgentLoop loop2 = new AgentLoop(p -> script2.remove(0),
            new AgentLoop.Controller() {
                public String snapshot() { return sampleTree().toPromptText(200); }
                public String execute(Action act) { return "不该执行"; }
                public String peekTarget(Action act) { return "发送"; }
            },
            (act, target) -> false, logs::add, fastConfig());
        check("loop rejected dangerous", loop2.run("发送消息", "com.example", "") == AgentLoop.Outcome.REJECTED);

        // 连续失败重规划上限
        AgentLoop loop3 = new AgentLoop(p -> "不是JSON",
            new AgentLoop.Controller() {
                public String snapshot() { return "（空）"; }
                public String execute(Action act) { return "ok"; }
            },
            (act, target) -> true, logs::add, fastConfig());
        check("loop failure cap", loop3.run("随便", "com.example", "") == AgentLoop.Outcome.FAILED);

        // 中途停止
        AgentLoop[] holder = new AgentLoop[1];
        AgentLoop loop4 = new AgentLoop(p -> { holder[0].stop(); return "{\"action\":\"wait\",\"ms\":1}"; },
            new AgentLoop.Controller() {
                public String snapshot() { return "（空）"; }
                public String execute(Action act) { return "ok"; }
            },
            (act, target) -> true, logs::add, fastConfig());
        holder[0] = loop4;
        check("loop stop", loop4.run("等待", "com.example", "") == AgentLoop.Outcome.STOPPED);

        System.out.println("RESULT passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }

    static AgentLoop.Config fastConfig() {
        AgentLoop.Config c = new AgentLoop.Config();
        c.stepDelayMs = 0;
        c.maxSteps = 25;
        return c;
    }
}
