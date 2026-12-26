import com.lucian.agentcontainer.agent.*;
import java.util.*;

/** v0.4.4 guest 自愈纯逻辑测试：注册表匹配 + 自愈状态机（fake 时钟/启动/发现）。 */
public class GuestHealTest {
    static int passed = 0, failed = 0;
    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }
    static GuestHeal.Entry entry(int pid, String guest, long ts) {
        GuestHeal.Entry e = new GuestHeal.Entry();
        e.pid = pid; e.socket = "agentcontainer-agent-" + pid;
        e.process = "com.lucian.agentcontainer:p0"; e.guestPackage = guest; e.ts = ts;
        e.source = "/test/agent-servers";
        return e;
    }
    static class FakeOps implements GuestHeal.Ops {
        long now = 0;
        int launches = 0;
        long registerAt = -1; // 相对 now 的注册时刻，-1 永不
        String launchText = "已启动：com.example.moect";
        public String discoverPing() {
            return registerAt >= 0 && now >= registerAt ? "agentcontainer-agent-4242" : null;
        }
        public String launch() { launches++; return launchText; }
        public void sleep(long ms) { now += ms; }
        public long now() { return now; }
    }

    public static void main(String[] args) {
        long now = 100000;
        // 注册表匹配：精确优先、新鲜优先、过期/宿主排除、去重
        List<GuestHeal.Entry> entries = Arrays.asList(
                entry(1, "com.other.app", now - 1000),
                entry(2, "com.example.moect", now - 5000),
                entry(3, "com.example.moect", now - 1000),
                entry(4, "com.example.moect", now - 60000),
                entry(5, "com.lucian.agentcontainer", now - 500),
                entry(3, "com.example.moect", now - 1000));
        List<GuestHeal.Entry> cands = GuestHeal.matchCandidates(
                entries, "com.example.moect", "com.lucian.agentcontainer", now, 15000);
        check("exact newest first", cands.get(0).pid == 3);
        check("exact before other", cands.get(1).pid == 2 && cands.get(2).pid == 4 && cands.get(3).pid == 1);
        check("stale exact kept for ping", cands.stream().anyMatch(e -> e.pid == 4));
        check("host excluded", cands.stream().noneMatch(e -> e.pid == 5));
        check("dedupe socket", cands.size() == 4);
        check("empty entries", GuestHeal.matchCandidates(
                Collections.emptyList(), "x", "host", now, 15000).isEmpty());

        // 动作分类
        check("click needs guest", GuestHeal.needsGuestProcess("click"));
        check("provider needs guest", GuestHeal.needsGuestProcess("call_provider"));
        check("grant host side", !GuestHeal.needsGuestProcess("grant_permission"));
        check("wait no guest", !GuestHeal.needsGuestProcess("wait"));

        // 已注册：不启动
        FakeOps ops = new FakeOps(); ops.registerAt = 0;
        GuestHeal.Result r = GuestHeal.heal(ops, 25000, 500, 10000);
        check("already registered ok", r.ok && !r.launched && ops.launches == 0);

        // 未启动→自动启动→3s 注册
        ops = new FakeOps(); ops.registerAt = 3000;
        r = GuestHeal.heal(ops, 25000, 500, 10000);
        check("auto launch then registered", r.ok && r.launched && r.launchCount == 1 && r.waitedMs == 3000);
        check("summary mentions auto launch", r.summary("com.example.moect").contains("已自动启动"));

        // 慢注册：10s 重拉一次，12s 注册
        ops = new FakeOps(); ops.registerAt = 12000;
        r = GuestHeal.heal(ops, 25000, 500, 10000);
        check("relaunch once", r.ok && r.launchCount == 2 && ops.launches == 2);

        // 永不注册：超时失败带引擎返回
        ops = new FakeOps(); ops.registerAt = -1; ops.launchText = "启动失败（无启动页面）";
        r = GuestHeal.heal(ops, 25000, 500, 10000);
        check("timeout fails", !r.ok && r.waitedMs >= 25000 && r.launchCount == 2);
        check("timeout summary real reason", r.summary("com.example.moect").contains("启动失败")
                && r.summary("com.example.moect").contains("超时"));

        // 启动抛异常不崩，计入原因
        FakeOps boom = new FakeOps() {
            @Override public String launch() { throw new RuntimeException("engine down"); }
        };
        r = GuestHeal.heal(boom, 2000, 500, 1000);
        check("launch exception captured", !r.ok && r.launchResult.contains("engine down"));

        // waitRegistered：不启动只等待
        ops = new FakeOps(); ops.registerAt = 2000;
        r = GuestHeal.waitRegistered(ops, 15000, 500);
        check("wait registered ok no launch", r.ok && ops.launches == 0 && r.waitedMs == 2000);
        ops = new FakeOps(); ops.registerAt = -1;
        r = GuestHeal.waitRegistered(ops, 3000, 500);
        check("wait registered timeout", !r.ok && r.waitedMs >= 3000);

        // 提示约束
        check("prompt forbids verbal claim", GuestHeal.PROMPT_RULES.contains("禁止")
                && GuestHeal.PROMPT_RULES.contains("声称已打开"));
        check("prompt auto start", GuestHeal.PROMPT_RULES.contains("自动启动")
                && GuestHeal.PROMPT_RULES.contains("snapshot 失败不是终点"));

        System.out.println("GuestHealTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
