package com.lucian.agentcontainer.harness;

import ai.koog.agents.core.tools.annotations.LLMDescription;
import ai.koog.agents.core.tools.annotations.Tool;
import ai.koog.agents.core.tools.reflect.ToolSet;
import android.content.Context;
import com.lucian.agentcontainer.AppLog;
import com.lucian.agentcontainer.Catalog;
import com.lucian.agentcontainer.Engine;
import com.lucian.agentcontainer.GuestApps;
import com.lucian.agentcontainer.agent.Action;
import com.lucian.agentcontainer.agent.GuestBridge;
import java.io.File;
import java.util.List;

/**
 * Harness 工具集（Koog ToolSet）：guest 全权限控制与文件/搜索/脚本/记忆/清单/定时/MCP
 * 同一框架注册。危险动作执行前经 Confirmer 确认；每步经 StepListener 汇报 UI 一行状态。
 */
public final class HarnessTools {
    public interface Confirmer { boolean confirm(String title, String detail); }
    public interface StepListener {
        void onStart(String tool, String argsSummary);
        void onEnd(String tool, String result, boolean ok);
    }

    public static final class Env {
        public final Context ctx;
        public final Store store;
        public final Workspace workspace;
        public final ModelProfiles profiles;
        public final long sessionId;
        public volatile String targetPkg;
        public final Confirmer confirmer;
        public final StepListener steps;
        public volatile boolean stopped;
        /** 无 Chrome 告知文本（ensureChrome 写入，命令结果首行带给用户）。 */
        public volatile String provisionNotice = "";
        /** 本轮已实际执行的工具数（Koog 失败兜底防重复执行用）。 */
        public final java.util.concurrent.atomic.AtomicInteger toolExecutions =
                new java.util.concurrent.atomic.AtomicInteger();
        private GuestBridge bridge;
        private String bridgePkg = "";

        public Env(Context ctx, long sessionId, String targetPkg, Confirmer c, StepListener s) {
            this.ctx = ctx.getApplicationContext();
            this.store = Store.get(ctx);
            this.workspace = new Workspace(new File(ctx.getFilesDir(), "workspace"));
            this.profiles = new ModelProfiles(ctx);
            this.sessionId = sessionId;
            this.targetPkg = targetPkg == null ? "" : targetPkg;
            this.confirmer = c; this.steps = s;
        }
        synchronized GuestBridge bridge() {
            if (bridge == null || !bridgePkg.equals(targetPkg)) {
                bridge = new GuestBridge(ctx, targetPkg);
                bridgePkg = targetPkg;
            }
            return bridge;
        }
        String run(String tool, String args, java.util.concurrent.Callable<String> body) {
            if (stopped) return "失败：任务已被用户停止";
            toolExecutions.incrementAndGet();
            if (steps != null) steps.onStart(tool, args);
            String result;
            boolean ok = true;
            try { result = body.call(); }
            catch (Exception e) { result = "失败：" + e.getMessage(); }
            if (result == null) result = "";
            if (result.startsWith("失败")) ok = false;
            store.addToolCall(sessionId, tool, args, result, ok ? "ok" : "failed");
            AppLog.log("[Tool] " + tool + " " + args + " -> " + clip(result, 200));
            if (steps != null) steps.onEnd(tool, result, ok);
            return clip(result, 12000);
        }
        public boolean confirmDanger(String detail) {
            return confirmer != null && confirmer.confirm("危险动作确认", detail + "\n\n确认执行吗？拒绝将跳过此动作。");
        }
        static String clip(String s, int max) {
            if (s == null) return "";
            return s.length() > max ? s.substring(0, max) + "…" : s;
        }
    }

    private HarnessTools() {}

    // ---------------- guest 全权限控制 ----------------
    public static final class GuestTools implements ToolSet {
        private final Env env;
        public GuestTools(Env env) { this.env = env; }

        @Tool @LLMDescription("列出容器内已装的 App（包名与名称），并指出当前目标 App")
        public String guest_list_apps() {
            return env.run("guest_list_apps", "", () -> {
                List<String> pkgs = GuestApps.knownPackages(env.ctx);
                if (pkgs.isEmpty()) return "容器内暂无 App。用户可在 Agent 菜单装入应用。";
                StringBuilder sb = new StringBuilder();
                for (String p : pkgs) sb.append(GuestApps.label(env.ctx, p)).append("（").append(p).append("）")
                        .append(p.equals(env.targetPkg) ? " ← 当前目标" : "").append('\n');
                return sb.toString().trim();
            });
        }

        @Tool @LLMDescription("打开容器内某个 App 并等待其客人进程 Agent 服务注册确认（真启动证据；失败返回真实原因，不要口头声称已打开）。参数 pkg 为包名，空则打开当前目标 App，并设为当前目标")
        public String guest_open_app(@LLMDescription("App 包名，可为空") String pkg) {
            return env.run("guest_open_app", pkg, () -> {
                String target = pkg == null || pkg.trim().isEmpty() ? env.targetPkg : pkg.trim();
                if (target.isEmpty()) return "失败：未选择目标 App";
                if (BrowserSkill.isBrowser(target)
                        && !GuestApps.knownPackages(env.ctx).contains(target)) {
                    com.lucian.agentcontainer.OfficialInstall.ChromeResult cr =
                            com.lucian.agentcontainer.OfficialInstall.ensureChrome(env);
                    if (cr.pkg == null) return cr.error;
                    env.provisionNotice = cr.notice;
                    target = cr.pkg;
                }
                env.targetPkg = target;
                env.store.updateSession(env.sessionId, null, null, target, null);
                return env.bridge().openAndWait(target);
            });
        }

        @Tool @LLMDescription("读当前目标 App 当前页面的控件树（不识屏）：返回页面名与控件编号/文字/id/可点可输入标记。目标 App 未启动时会自动启动并等待注册再读，不要因未启动放弃或让用户手动打开；失败返回真实原因。操作前先读")
        public String guest_snapshot() {
            return env.run("guest_snapshot", env.targetPkg, () -> {
                if (env.targetPkg.isEmpty()) return "失败：未选择目标 App，先 guest_list_apps / guest_open_app";
                return env.bridge().snapshot();
            });
        }

        @Tool @LLMDescription("目标 App 的动作目录：全部页面（含未导出）、广播接收器、Provider、声明权限")
        public String guest_catalog() {
            return env.run("guest_catalog", env.targetPkg, () -> {
                if (env.targetPkg.isEmpty()) return "失败：未选择目标 App";
                return env.bridge().catalogText(GuestApps.apkFileFor(env.ctx, env.targetPkg));
            });
        }

        @Tool @LLMDescription("在目标 App 里执行一个动作，actionJson 为 JSON：{\"action\":\"snapshot\"}（读控件树，等首帧+UI归因，与 guest_snapshot 同）/ {\"action\":\"click\",\"index\":3} / {\"action\":\"click\",\"text\":\"保存\"} / {\"action\":\"input\",\"index\":2,\"text\":\"35\"} / {\"action\":\"key\",\"key\":\"enter\"}（回车/搜索提交，key 可为 enter/search/done/back）/ {\"action\":\"swipe\",\"direction\":\"up\"} / {\"action\":\"back\"} / {\"action\":\"open_page\",\"page\":\"完整Activity类名或深链接\"} / {\"action\":\"wait\",\"ms\":1000} / {\"action\":\"send_broadcast\",\"text\":\"广播action\",\"component\":\"包/类\"} / {\"action\":\"call_provider\",\"op\":\"query|insert|update|delete|call\",\"uri\":\"content://...\",\"values\":{},\"where\":\"\"} / {\"action\":\"grant_permission\",\"permission\":\"android.permission.XXX\"} / {\"action\":\"list_guest_dir\",\"path\":\"相对路径\"} / {\"action\":\"read_guest_file\",\"path\":\"相对路径\"}。Chrome 爬虫：{\"action\":\"open_url\",\"uri\":\"https://example.com\"} 打开网址判定（欢迎页不登录跳过）/ {\"action\":\"web_search\",\"text\":\"关键词\",\"engine\":\"google\"} / {\"action\":\"extract\"} 提取标题链接正文 / {\"action\":\"forward\"} / {\"action\":\"reload\"}。目标 App 未启动时 snapshot/click/input/swipe/back/广播/Provider 会自动启动并等待注册再执行；open_page 等注册确认。危险动作（发送/支付/删除/发布/Provider写/授权）会先请用户确认。工具未成功前禁止声称已打开/已完成")
        public String guest_action(@LLMDescription("动作 JSON") String actionJson) {
            return env.run("guest_action", Env.clip(actionJson, 200),
                    () -> executeGuestAction(env, env.targetPkg, actionJson));
        }

        @Tool @LLMDescription("查看目标 App 客人数据目录（只读列举路径/大小）")
        public String guest_data_dir() {
            return env.run("guest_data_dir", env.targetPkg, () -> {
                if (env.targetPkg.isEmpty()) return "失败：未选择目标 App";
                return Catalog.listDataDir(env.ctx, env.targetPkg);
            });
        }

        @Tool @LLMDescription("在虚拟系统内授予目标 App 其声明的全部权限（危险动作，需用户确认）。真实硬件能力还需宿主本身持有权限")
        public String guest_grant_all_permissions() {
            return env.run("guest_grant_all_permissions", env.targetPkg, () -> {
                if (env.targetPkg.isEmpty()) return "失败：未选择目标 App";
                File apk = GuestApps.apkFileFor(env.ctx, env.targetPkg);
                if (apk == null) return "失败：本地无该 App 的 APK 副本，无法读声明权限";
                Catalog.Result r = Catalog.analyze(env.ctx, apk);
                if (r.permissions.isEmpty()) return "该 App 未声明权限";
                if (!env.confirmDanger("将在虚拟系统内授予 " + env.targetPkg + " 其声明的全部 "
                        + r.permissions.size() + " 项权限。"))
                    return "用户拒绝授权，未做任何修改";
                StringBuilder sb = new StringBuilder();
                for (String perm : r.permissions) sb.append(env.bridge().grantPermission(env.targetPkg, perm)).append('\n');
                return sb.toString().trim();
            });
        }

        @Tool @LLMDescription("经 Chrome 搜索某 App 官方 APK 并下载装入容器（只官方域名、校验包名与签名、装入前用户确认；无 Chrome 时先告知用户再自动装 Chrome）。参数 name 如 微信/Telegram/Firefox/Chrome")
        public String install_official_app(@LLMDescription("App 名称") String name) {
            return env.run("install_official_app", name,
                    () -> com.lucian.agentcontainer.OfficialInstall
                            .installKnownApp(env, name, false));
        }
    }

    /**
     * guest 动作统一执行路径（模型 guest_action / 远程 /guest / 本地命令共用）：
     * 解析动作 → peek 目标控件 → 危险判定（复用 Action.isDangerous）→
     * 经 env.confirmer 在手机端确认 → GuestBridge.execute。
     * 拒绝返回以「用户拒绝了危险动作」开头，失败返回以「失败」开头或抛异常给调用方。
     */
    public static String executeGuestAction(Env env, String pkg, String actionJson) throws Exception {
        if (pkg == null || pkg.trim().isEmpty()) return "失败：未选择目标 App";
        env.targetPkg = pkg.trim();
        Action a = Action.parse(actionJson);
        if (BrowserSkill.isBrowser(env.targetPkg)
                && !GuestApps.knownPackages(env.ctx).contains(env.targetPkg)) {
            com.lucian.agentcontainer.OfficialInstall.ChromeResult cr =
                    com.lucian.agentcontainer.OfficialInstall.ensureChrome(env);
            if (cr.pkg == null) return cr.error;
            env.provisionNotice = cr.notice;
            env.targetPkg = cr.pkg;
        }
        String targetText = "";
        try { targetText = env.bridge().peekTarget(a); } catch (Exception ignored) {}
        if (a.isDangerous(targetText)) {
            if (!env.confirmDanger("Agent 即将在 " + GuestApps.label(env.ctx, env.targetPkg)
                    + " 执行危险动作：" + a.describe()
                    + (targetText.isEmpty() ? "" : "\n目标控件：" + targetText)))
                return "用户拒绝了危险动作，未做任何修改：" + a.describe();
        }
        return env.bridge().execute(a);
    }

    // ---------------- 文件工作区 ----------------
    public static final class FileTools implements ToolSet {
        private final Env env;
        public FileTools(Env env) { this.env = env; }

        @Tool @LLMDescription("列出 Agent 工作区文件（path 为相对目录，空为根）")
        public String file_list(@LLMDescription("相对目录，可为空") String path) {
            return env.run("file_list", path, () -> env.workspace.list(path));
        }
        @Tool @LLMDescription("读工作区文本文件（相对路径，1MB 上限）")
        public String file_read(@LLMDescription("相对路径") String path) {
            return env.run("file_read", path, () -> env.workspace.read(path));
        }
        @Tool @LLMDescription("写工作区文本文件（覆盖；append=true 时追加）")
        public String file_write(@LLMDescription("相对路径") String path,
                                 @LLMDescription("文件内容") String content,
                                 @LLMDescription("是否追加") boolean append) {
            return env.run("file_write", path, () -> env.workspace.write(path, content, append));
        }
        @Tool @LLMDescription("删除工作区文件/目录（危险动作，需用户确认）")
        public String file_delete(@LLMDescription("相对路径") String path) {
            return env.run("file_delete", path, () -> {
                if (!env.confirmDanger("删除工作区 " + path + "，不可恢复。"))
                    return "用户拒绝删除，未做任何修改";
                return env.workspace.delete(path);
            });
        }
    }

    // ---------------- 联网 / MCP ----------------
    public static final class WebToolSet implements ToolSet {
        private final Env env;
        public WebToolSet(Env env) { this.env = env; }

        @Tool @LLMDescription("联网搜索（需用户在设置里配置搜索服务；未配置会明确提示）。结论引用来源链接")
        public String web_search(@LLMDescription("搜索关键词") String query) {
            return env.run("web_search", query,
                    () -> WebTools.search(env.profiles.searchEndpoint(), env.profiles.searchKey(), query));
        }
        @Tool @LLMDescription("抓取公开网页正文（http/https 链接）")
        public String web_fetch(@LLMDescription("网页 URL") String url) {
            return env.run("web_fetch", url, () -> WebTools.fetchUrl(url));
        }
        @Tool @LLMDescription("列出已配置 MCP 服务器的工具（Streamable HTTP；未配置会明确提示）")
        public String mcp_list_tools() {
            return env.run("mcp_list_tools", "",
                    () -> WebTools.mcp(env.profiles.mcpUrl(), env.profiles.mcpKey(), "tools/list", "", ""));
        }
        @Tool @LLMDescription("调用 MCP 工具（toolName 工具名，argsJson 参数 JSON 对象）")
        public String mcp_call(@LLMDescription("工具名") String toolName,
                               @LLMDescription("参数 JSON") String argsJson) {
            return env.run("mcp_call", toolName,
                    () -> WebTools.mcp(env.profiles.mcpUrl(), env.profiles.mcpKey(), "tools/call", toolName, argsJson));
        }
    }

    // ---------------- 脚本/记忆/清单/定时/技能 ----------------
    public static final class MiscTools implements ToolSet {
        private final Env env;
        public MiscTools(Env env) { this.env = env; }

        @Tool @LLMDescription("受限沙盒脚本计算：表达式/赋值/字符串函数（如 x=3*7; print(x)）。不能跑系统命令、不能访问文件网络")
        public String script_run(@LLMDescription("脚本代码") String code) {
            return env.run("script_run", Env.clip(code, 120), () -> {
                try { return ScriptEngine.run(code); }
                catch (Exception e) { return "失败：脚本错误 " + e.getMessage(); }
            });
        }
        @Tool @LLMDescription("把一条长期记忆存入跨会话记忆（用户偏好/事实；不要记密码等敏感信息）")
        public String memory_remember(@LLMDescription("记忆内容") String content) {
            return env.run("memory_remember", Env.clip(content, 80), () -> {
                env.store.addMemory(content);
                return "已记住：" + content;
            });
        }
        @Tool @LLMDescription("列出全部跨会话记忆（带编号）")
        public String memory_list() {
            return env.run("memory_list", "", () -> {
                List<String[]> ms = env.store.memories();
                if (ms.isEmpty()) return "（暂无跨会话记忆）";
                StringBuilder sb = new StringBuilder();
                for (String[] m : ms) sb.append('#').append(m[0]).append(' ').append(m[1]).append('\n');
                return sb.toString().trim();
            });
        }
        @Tool @LLMDescription("删除一条跨会话记忆（按编号，危险动作需确认）")
        public String memory_forget(@LLMDescription("记忆编号") long id) {
            return env.run("memory_forget", String.valueOf(id), () -> {
                if (!env.confirmDanger("删除跨会话记忆 #" + id))
                    return "用户拒绝，未做任何修改";
                env.store.deleteMemory(id);
                return "已删除记忆 #" + id;
            });
        }
        @Tool @LLMDescription("给当前会话任务清单加一项")
        public String todo_add(@LLMDescription("任务内容") String text) {
            return env.run("todo_add", text, () -> "已加入清单 #" + env.store.addTodo(env.sessionId, text) + "：" + text);
        }
        @Tool @LLMDescription("列出当前会话任务清单与完成状态")
        public String todo_list() {
            return env.run("todo_list", "", () -> {
                List<Store.Todo> ts = env.store.todos(env.sessionId);
                if (ts.isEmpty()) return "（清单为空）";
                StringBuilder sb = new StringBuilder();
                for (Store.Todo t : ts) sb.append(t.done ? "☑ " : "☐ ").append('#').append(t.id).append(' ').append(t.text).append('\n');
                return sb.toString().trim();
            });
        }
        @Tool @LLMDescription("把清单项标记完成/未完成")
        public String todo_done(@LLMDescription("清单编号") long id, @LLMDescription("是否完成") boolean done) {
            return env.run("todo_done", id + "=" + done, () -> {
                env.store.setTodoDone(id, done);
                return "清单 #" + id + (done ? " 已完成" : " 已恢复未完成");
            });
        }
        @Tool @LLMDescription("建定时任务：whenText 如「30分钟后」「2小时后」「明天9点」「每天9点」，到点通知并在打开 Agent 时执行 prompt。省电策略可能延迟，不保证准时")
        public String schedule_create(@LLMDescription("任务标题") String title,
                                      @LLMDescription("到点执行的指令") String prompt,
                                      @LLMDescription("时间描述") String whenText) {
            return env.run("schedule_create", title + " " + whenText, () -> {
                long[] w = Scheduler.parseWhen(whenText, System.currentTimeMillis());
                if (w == null) return "失败：解析不了时间「" + whenText + "」，请用「30分钟后/2小时后/明天9点/每天9点」";
                Store.Schedule s = new Store.Schedule();
                s.title = title; s.prompt = prompt; s.sessionId = env.sessionId;
                s.triggerAt = w[0]; s.repeatMs = w[1]; s.enabled = true;
                s.id = env.store.saveSchedule(s);
                Scheduler.arm(env.ctx, s);
                return "已建定时任务 #" + s.id + "「" + title + "」，"
                        + new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(new java.util.Date(w[0]))
                        + (w[1] > 0 ? " 起每天重复" : "") + "。到点通知，打开 Agent 自动执行（省电可能延迟）。";
            });
        }
        @Tool @LLMDescription("列出定时任务")
        public String schedule_list() {
            return env.run("schedule_list", "", () -> {
                List<Store.Schedule> ss = env.store.schedules();
                if (ss.isEmpty()) return "（暂无定时任务）";
                StringBuilder sb = new StringBuilder();
                java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA);
                for (Store.Schedule s : ss) sb.append('#').append(s.id).append(' ').append(s.title)
                        .append(s.enabled ? " [开]" : " [关]").append(' ')
                        .append(fmt.format(new java.util.Date(s.triggerAt)))
                        .append(s.repeatMs > 0 ? " 每天" : "").append("：").append(s.prompt).append('\n');
                return sb.toString().trim();
            });
        }
    }
}
