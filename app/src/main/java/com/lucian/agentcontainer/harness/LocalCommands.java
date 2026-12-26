package com.lucian.agentcontainer.harness;

import com.lucian.agentcontainer.GuestApps;
import com.lucian.agentcontainer.agent.GuestBridge;
import com.lucian.agentcontainer.agent.Json;
import com.lucian.agentcontainer.agent.Node;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 无模型 Key 时的本地命令兜底（明确标注本地规则，非模型规划）。
 * v0.4.5 补齐操控命令：/点 /输入 /滑动 /返回 /搜索，与模型 guest_action
 * 走同一路径（HarnessTools.executeGuestAction → GuestBridge.execute，
 * 含自动启动自愈与危险动作手机端确认）；失败返回真实原因。
 */
public final class LocalCommands {
    private LocalCommands() {}

    public static boolean isCommand(String text) {
        return text != null && text.trim().startsWith("/");
    }

    public static String help() {
        return "本地命令（无模型时可用）：\n"
                + "/应用 列容器内 App\n/打开 <包名或名称> 打开 App\n/页面 读目标 App 控件树\n"
                + "/guest snapshot [包名或名称] 读指定 App 控件树（等首帧+UI归因，远程同名动作）\n"
                + "/保活 BlackBox daemon/电池白名单/freezer 自检\n"
                + "/点 <序号或文字> 点击控件（如 /点 12 或 /点 首页）\n"
                + "/输入 <序号> <文字> 向可输入控件输入（如 /输入 5 午餐35）\n"
                + "/滑动 <up/down/left/right> 滑动页面\n/返回 返回上一页\n"
                + "/搜索 <关键词> 搜索闭环：点入口→输入→提交→验证结果页\n"
                + "/浏览器 <网址或搜索词> Chrome 打开并判定（欢迎页不登录跳过）\n"
                + "/提取 [网址] Chrome 当前页标题/链接/正文结构化提取\n"
                + "/前进 /刷新 浏览器前进/刷新\n/标签 [新标签] Chrome 标签切换/新开标签\n"
                + "/下载 Chrome 下载提示确认（需用户确认）\n"
                + "/装入 <App名> 经 Chrome 搜官方 APK 下载装入容器（如 /装入 微信；无 Chrome 先告知再自动装）\n"
                + "/文件 [目录] 列工作区\n/读 <路径> 读文件\n/记忆 列跨会话记忆\n/清单 列任务清单\n"
                + "/脚本 <表达式> 受限脚本计算\n/定时 列定时任务\n"
                + "配好模型（菜单→模型设置）后可直接用自然语言让我操作 App 与做任务。";
    }

    public static String execute(HarnessTools.Env env, String text) {
        String t = text.trim();
        String[] parts = t.split("\\s+", 2);
        String cmd = parts[0];
        String arg = parts.length > 1 ? parts[1].trim() : "";
        try {
            switch (cmd) {
                case "/帮助": case "/help": return help();
                case "/应用": {
                    List<String> pkgs = GuestApps.knownPackages(env.ctx);
                    if (pkgs.isEmpty()) return "容器内暂无 App。用菜单「装入应用」装入。";
                    StringBuilder sb = new StringBuilder();
                    for (String p : pkgs) sb.append(GuestApps.label(env.ctx, p)).append("（").append(p).append("）\n");
                    return sb.toString().trim();
                }
                case "/打开": {
                    String pkg = resolvePkg(env, arg);
                    if (pkg == null) return "找不到 App「" + arg + "」，先 /应用 看列表";
                    env.targetPkg = pkg;
                    env.store.updateSession(env.sessionId, null, null, pkg, null);
                    return env.bridge().openAndWait(pkg);
                }
                case "/页面":
                case "/snapshot":
                    if (env.targetPkg.isEmpty()) return "未选择目标 App，先 /打开";
                    return env.bridge().snapshot();
                case "/guest": return guestCommand(env, arg);
                case "/保活": {
                    String pkgNote = env.targetPkg.isEmpty() ? ""
                            : "\n目标 App：" + env.targetPkg
                            + (env.bridge().lastFreezerNote().isEmpty() ? ""
                            : "\n最近冻结判定：" + env.bridge().lastFreezerNote());
                    return env.bridge().keepAliveStatus() + pkgNote
                            + "\n说明：guest 切后台后可能被系统 freezer 冻结（心跳停滞/ping 超时），"
                            + "拉前台 /打开 可唤醒；daemon 保活通知应在通知栏可见。";
                }
                case "/点": return click(env, arg);
                case "/输入": return input(env, arg);
                case "/滑动": {
                    String dir = CommandParse.parseDirection(arg);
                    if (dir == null) return "滑动方向须为 up/down/left/right（或上/下/左/右），收到「" + arg + "」";
                    return guestAction(env, actionJson("swipe", "direction", dir));
                }
                case "/返回": return guestAction(env, actionJson("back"));
                case "/搜索": return search(env, arg);
                case "/浏览器": return browser(env, arg);
                case "/提取": {
                    String pkg = ensureBrowserTarget(env);
                    if (pkg == null) return env.provisionNotice;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("action", "extract");
                    if (!arg.isEmpty()) m.put("uri", arg);
                    return env.provisionNotice
                            + HarnessTools.executeGuestAction(env, pkg, Json.write(m));
                }
                case "/前进": {
                    String pkg = ensureBrowserTarget(env);
                    if (pkg == null) return env.provisionNotice;
                    return env.provisionNotice + HarnessTools.executeGuestAction(
                            env, pkg, "{\"action\":\"forward\"}");
                }
                case "/刷新": {
                    String pkg = ensureBrowserTarget(env);
                    if (pkg == null) return env.provisionNotice;
                    return env.provisionNotice + HarnessTools.executeGuestAction(
                            env, pkg, "{\"action\":\"reload\"}");
                }
                case "/标签": {
                    String pkg = ensureBrowserTarget(env);
                    if (pkg == null) return env.provisionNotice;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("action", "tabs");
                    if (!arg.isEmpty()) m.put("text", arg);
                    return env.provisionNotice + HarnessTools.executeGuestAction(
                            env, pkg, Json.write(m));
                }
                case "/下载": {
                    String pkg = ensureBrowserTarget(env);
                    if (pkg == null) return env.provisionNotice;
                    return env.provisionNotice + HarnessTools.executeGuestAction(
                            env, pkg, "{\"action\":\"download\"}");
                }
                case "/装入": {
                    if (arg.isEmpty()) return "用法：/装入 <App名>（如 /装入 微信）";
                    return com.lucian.agentcontainer.OfficialInstall
                            .installKnownApp(env, arg, false);
                }
                case "/文件": return env.workspace.list(arg);
                case "/读": return env.workspace.read(arg);
                case "/记忆": {
                    List<String[]> ms = env.store.memories();
                    if (ms.isEmpty()) return "（暂无跨会话记忆）";
                    StringBuilder sb = new StringBuilder();
                    for (String[] m : ms) sb.append('#').append(m[0]).append(' ').append(m[1]).append('\n');
                    return sb.toString().trim();
                }
                case "/清单": {
                    List<Store.Todo> ts = env.store.todos(env.sessionId);
                    if (ts.isEmpty()) return "（清单为空）";
                    StringBuilder sb = new StringBuilder();
                    for (Store.Todo x : ts) sb.append(x.done ? "☑ " : "☐ ").append(x.text).append('\n');
                    return sb.toString().trim();
                }
                case "/脚本": return ScriptEngine.run(arg);
                case "/定时": {
                    List<Store.Schedule> ss = env.store.schedules();
                    if (ss.isEmpty()) return "（暂无定时任务）";
                    StringBuilder sb = new StringBuilder();
                    java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA);
                    for (Store.Schedule s : ss) sb.append(s.title).append(s.enabled ? " [开] " : " [关] ")
                            .append(fmt.format(new java.util.Date(s.triggerAt))).append("：").append(s.prompt).append('\n');
                    return sb.toString().trim();
                }
                default: return "不认识的本地命令 " + cmd + "。\n" + help();
            }
        } catch (Exception e) {
            return "本地命令失败：" + e.getMessage();
        }
    }

    // ---------------- v0.4.5 操控命令 ----------------

    /**
     * /guest snapshot [包名或名称]（v0.4.8）：与远程 POST /guest
     * {"action":{"action":"snapshot"}}、模型 guest_action 同一路径
     * （HarnessTools.executeGuestAction → GuestBridge.execute snapshot，
     * 含自愈启动、等首帧、UI 归因）。指定 App 时同时设为当前目标。
     */
    private static String guestCommand(HarnessTools.Env env, String arg) throws Exception {
        String[] parts = arg.split("\\s+", 2);
        String sub = parts.length > 0 ? parts[0].trim().toLowerCase() : "";
        String rest = parts.length > 1 ? parts[1].trim() : "";
        if (!"snapshot".equals(sub)) {
            return "用法：/guest snapshot [包名或名称]（读控件树，等首帧+UI归因）";
        }
        String pkg = rest.isEmpty() ? env.targetPkg : resolvePkg(env, rest);
        if (pkg == null || pkg.isEmpty()) {
            return "找不到 App「" + rest + "」，先 /应用 看列表，或先 /打开 选择目标";
        }
        return HarnessTools.executeGuestAction(env, pkg, "{\"action\":\"snapshot\"}");
    }

    private static String requireTarget(HarnessTools.Env env) {
        return env.targetPkg.isEmpty() ? "未选择目标 App，先 /打开 <包名或名称>" : null;
    }

    /** 统一走 guest_action 同路径（危险确认 + GuestBridge.execute 自愈）。 */
    private static String guestAction(HarnessTools.Env env, String actionJson) throws Exception {
        String err = requireTarget(env);
        if (err != null) return err;
        return HarnessTools.executeGuestAction(env, env.targetPkg, actionJson);
    }

    private static String actionJson(String type, String... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", type);
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return Json.write(m);
    }

    private static String click(HarnessTools.Env env, String arg) throws Exception {
        if (arg.isEmpty()) return "用法：/点 <序号或文字>，序号来自 /页面 的 #编号";
        CommandParse.ClickArg ca = CommandParse.parseClick(arg);
        // 先读一次控件树：校验序号/文字真实存在，并给危险判定提供目标控件文字
        String err = requireTarget(env);
        if (err != null) return err;
        GuestBridge bridge = env.bridge();
        bridge.snapshot();
        Node tree = bridge.lastTree();
        if (tree == null) return "失败：读不到当前控件树（页面：" + bridge.lastActivity()
                + "），无法确认点击目标，先 /页面 看真实原因";
        if (ca.isIndex()) {
            Node hit = tree.findByIndex(ca.index);
            if (hit == null) return "失败：当前页面没有 #" + ca.index + " 控件（控件树共 "
                    + tree.countInteresting() + " 个有信息量控件），先 /页面 重新确认编号";
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("action", "click"); m.put("index", ca.index);
            return guestAction(env, Json.write(m));
        }
        Node hit = tree.findByText(ca.text);
        if (hit == null) return "失败：当前页面找不到文字「" + ca.text + "」的控件，先 /页面 看当前页控件，"
                + "或 /滑动 后再试";
        return guestAction(env, actionJson("click", "text", ca.text));
    }

    private static String input(HarnessTools.Env env, String arg) throws Exception {
        CommandParse.InputArg ia = CommandParse.parseInput(arg);
        if (ia == null) return "用法：/输入 <序号> <文字>，序号来自 /页面 中带 [可输入] 的 #编号";
        String err = requireTarget(env);
        if (err != null) return err;
        GuestBridge bridge = env.bridge();
        bridge.snapshot();
        Node tree = bridge.lastTree();
        if (tree == null) return "失败：读不到当前控件树（页面：" + bridge.lastActivity()
                + "），无法确认输入目标，先 /页面 看真实原因";
        Node hit = tree.findByIndex(ia.index);
        if (hit == null) return "失败：当前页面没有 #" + ia.index + " 控件，先 /页面 重新确认编号";
        if (!hit.editable) return "失败：#" + ia.index + "（" + hit.cls
                + (hit.text.isEmpty() ? "" : "「" + hit.text + "」")
                + "）不是可输入控件，选 /页面 中带 [可输入] 的编号";
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", "input"); m.put("index", ia.index); m.put("text", ia.text);
        return guestAction(env, Json.write(m));
    }

    /**
     * /搜索 <关键词> 闭环（v0.4.8，淘宝搜索未闭环修复）：
     * 读控件树 → 找搜索入口点击（已有真输入框且无入口时直接用）→
     * 等搜索页首帧轮询找可输入框 → 输入 → 回读验证输入框含关键词 →
     * 点「搜索」提交按钮（无按钮走回车键）→ 等结果页轮询验证
     * （关键词出现在结果页 + 结果特征）。每阶段证据进日志，
     * 未闭环如实报卡在哪一步，不口头声称搜到了。
     * 淘宝首页搜索框多为入口（热词文字）不是输入框：有适配入口时优先点入口，
     * 避免在入口上 input 无跳转（v0.4.6 复测「搜索栏点击不跳转」同类问题）。
     */
    /** v0.4.16 index 身份复核：点击/输入请求同时带 id（有则带），
     * guest 侧优先按 id 回查，树变化 index 漂移时不点错控件。 */
    private static Map<String, Object> nodeRef(String action, Node n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", action); m.put("index", n.index);
        if (n.id != null && !n.id.isEmpty()) m.put("id", n.id);
        return m;
    }

    private static String search(HarnessTools.Env env, String keyword) throws Exception {
        if (keyword.isEmpty()) return "用法：/搜索 <关键词>";
        String err = requireTarget(env);
        if (err != null) return err;
        GuestBridge bridge = env.bridge();
        long searchStartMs = System.currentTimeMillis();
        String snap = bridge.snapshot();
        Node tree = bridge.lastTree();
        if (tree == null) return "失败：读不到当前控件树（页面：" + bridge.lastActivity()
                + "），无法找搜索框。snapshot 结果：" + snap;
        StringBuilder log = new StringBuilder();
        String homeActivity0 = bridge.lastActivity();
        Node editable = AppAdapters.findEditable(tree);
        Node entry = AppAdapters.findSearchEntry(tree, env.targetPkg);
        // v0.4.15 首帧/多进程选错时首个 snapshot 可能稀疏无入口：
        // 入口与输入框都找不到时轮询重读约 6s 再判定，不一次失败。
        for (int i = 0; i < SearchPrep.STAGE_MAX_SNAPSHOTS && entry == null && editable == null; i++) {
            Thread.sleep(700);
            bridge.snapshot();
            tree = bridge.lastTree();
            if (tree == null) continue;
            editable = AppAdapters.findEditable(tree);
            entry = AppAdapters.findSearchEntry(tree, env.targetPkg);
        }
        // 入口与输入框是同一节点且文字是搜索提示时，它多半是入口，先点它进搜索页
        boolean entryIsEditable = entry != null && editable != null && entry.index == editable.index;
        boolean preferEntry = entry != null && (editable == null || entryIsEditable
                || AppAdapters.isKnown(env.targetPkg));
        if (preferEntry) {
            // v0.4.10 真点闭环：①performClick 可点祖先 ②真点触摸占位中心
            // ③真点触摸入口容器中心。每段后等 EditText 出现（轮询约 3s），
            // 出现即进输入；三段都不出现才报卡点并附当前 Activity。
            String homeActivity = bridge.lastActivity();
            editable = null;
            for (int attempt = 1; attempt <= 3 && editable == null; attempt++) {
                bridge.snapshot();
                tree = bridge.lastTree();
                if (tree == null) break;
                Node curEntry = AppAdapters.findSearchEntry(tree, env.targetPkg);
                Node placeholder = AppAdapters.findSearchPlaceholder(tree, env.targetPkg);
                Node target = attempt == 2 && placeholder != null ? placeholder : curEntry;
                if (target == null) {
                    editable = AppAdapters.findEditable(tree);
                    break;
                }
                Map<String, Object> m = nodeRef("click", target);
                if (attempt >= 2) m.put("mode", "touch");
                String how = attempt == 1 ? "点击搜索入口" : "真点搜索占位/入口";
                log.append(how).append(" #").append(target.index);
                if (!target.text.isEmpty()) log.append("「").append(target.text).append("」");
                else if (!target.desc.isEmpty()) log.append("「").append(target.desc).append("」");
                else if (!target.id.isEmpty()) log.append(" id=").append(target.id);
                log.append("；");
                String r = guestAction(env, Json.write(m));
                if (r.startsWith("失败") || r.startsWith("用户拒绝")) return log + r;
                log.append(r).append("；");
                for (int i = 0; i < 6 && editable == null; i++) {
                    Thread.sleep(500);
                    bridge.snapshot();
                    tree = bridge.lastTree();
                    if (tree != null) editable = AppAdapters.findEditable(tree);
                }
                if (editable == null) {
                    log.append("第").append(attempt).append("段后仍无 EditText（页面：")
                            .append(bridge.lastActivity()).append("）；");
                }
            }
            if (tree == null) return log + "失败：点击搜索入口后读不到控件树（页面："
                    + bridge.lastActivity() + "），先 /guest snapshot 看真实原因";
            if (editable == null) return log + "失败：三段点击（祖先/真点占位/真点入口）后仍无可输入 EditText"
                    + "（首页：" + homeActivity + "，当前：" + bridge.lastActivity()
                    + "），可能被登录墙/隐私弹窗挡住或搜索页自绘，先 /guest snapshot 确认归因";
            log.append("搜索页 EditText #").append(editable.index)
                    .append(editable.id.isEmpty() ? "" : " id=" + editable.id).append("；");
        } else if (editable == null) {
            return "失败：当前页面找不到搜索入口与可输入框（已按适配候选与通用「搜索」/id 含 search 查找），"
                    + "先 /guest snapshot 看当前页，或 /点 进含搜索的 tab 后再 /搜索";
        }
        // v0.4.14 伪输入框（淘宝 searchEdit TextView）：直接 setText
        // 回显会被标签容器覆盖、提交回首页。先真点进入编辑态，等真
        // EditText 出现后在其上输入；不出现才对伪输入框输入。
        if (!editable.editable) {
            // v0.4.16：先 performClick 伪框（带 id 身份），无真框再真点
            // 触摸；每段后轮询真 EditText（findEditable v2 真框恒优先，
            // 修 v0.4.15 伪框评分反转选不回真框）。bounds 未布局时
            // guest 触摸坐标兜底父容器中心，不再点到 (0,y)。
            for (int attempt = 1; attempt <= 2 && !editable.editable; attempt++) {
                Map<String, Object> cm = nodeRef("click", editable);
                if (attempt == 2) cm.put("mode", "touch");
                String cr = guestAction(env, Json.write(cm));
                log.append(attempt == 1 ? "点击伪输入框进编辑态：" : "真点伪输入框进编辑态：")
                        .append(cr).append("；");
                for (int i = 0; i < SearchPrep.STAGE_MAX_SNAPSHOTS; i++) {
                    Thread.sleep(500);
                    bridge.snapshot();
                    tree = bridge.lastTree();
                    Node real = tree == null ? null : AppAdapters.findEditable(tree);
                    if (real != null && real.editable) {
                        editable = real;
                        log.append("编辑态 EditText #").append(real.index)
                                .append(real.id.isEmpty() ? "" : " id=" + real.id).append("；");
                        break;
                    }
                    if (real != null) editable = real;
                }
            }
            if (!editable.editable) {
                log.append("未出现真 EditText，对伪输入框 ")
                        .append(editable.id.isEmpty() ? "#" + editable.index : "id=" + editable.id)
                        .append(" 直接输入；");
            }
        }
        // 输入（关键词含危险词时经 executeGuestAction 手机端确认）
        Map<String, Object> m = nodeRef("input", editable); m.put("text", keyword);
        String r = guestAction(env, Json.write(m));
        if (r.startsWith("失败") || r.startsWith("用户拒绝")) return log + r;
        log.append(r).append("；");
        // 回读验证输入回显
        bridge.snapshot();
        tree = bridge.lastTree();
        boolean echoed = tree != null && AppAdapters.editableContains(tree, keyword);
        if (!echoed && tree != null) {
            // v0.4.10：回显未验证时真点输入框聚焦后重输一次
            Node again = AppAdapters.findEditable(tree);
            if (again != null) {
                Map<String, Object> cm = nodeRef("click", again); cm.put("mode", "touch");
                guestAction(env, Json.write(cm));
                Thread.sleep(400);
                Map<String, Object> im = nodeRef("input", again); im.put("text", keyword);
                guestAction(env, Json.write(im));
                bridge.snapshot();
                tree = bridge.lastTree();
                echoed = tree != null && AppAdapters.editableContains(tree, keyword);
                log.append("聚焦重输后");
            }
        }
        log.append(echoed ? "输入回显已验证；" : "输入回显未验证（输入框文字未含关键词，可能自绘输入框）；");
        // 提交：优先「搜索」按钮，无按钮走回车键
        Node submit = tree == null ? null : AppAdapters.findSubmitButton(tree);
        if (submit != null) {
            Map<String, Object> sm = nodeRef("click", submit);
            String sr = guestAction(env, Json.write(sm));
            if (sr.startsWith("失败") || sr.startsWith("用户拒绝")) return log + "提交失败：" + sr;
            log.append("已点击搜索提交 #").append(submit.index).append("；");
        } else {
            String kr = guestAction(env, actionJson("key", "text", "enter"));
            if (kr.startsWith("失败") || kr.startsWith("用户拒绝")) return log + "回车提交失败：" + kr;
            log.append("无搜索按钮，已回车提交；");
        }
        // 等结果页并验证闭环：verifyV2 带 Activity 迁移判定
        // （回首页/仍在搜索页/环境拦截四分），全局截止 150s 防远程
        // 线程被嵌套轮询占满。起始页本身是搜索页时不把同 Activity
        // 误判回首页（淘宝结果页与搜索页同为 SearchActivity）。
        String homeForVerify = homeActivity0 != null
                && !homeActivity0.toLowerCase().contains("search") ? homeActivity0 : "";
        SearchPrep.Verify verify = null;
        for (int i = 0; i < 24; i++) {
            if (System.currentTimeMillis() - searchStartMs >= SearchPrep.SEARCH_DEADLINE_MS) {
                log.append("搜索全局截止 150s 已到，停止轮询；");
                break;
            }
            Thread.sleep(700);
            bridge.snapshot();
            tree = bridge.lastTree();
            if (tree == null) continue;
            verify = SearchPrep.verifyV2(tree, keyword, homeForVerify, bridge.lastActivity());
            if (verify.ok()) break;
        }
        if (verify != null && verify.ok()) {
            return log + (verify.kind == SearchPrep.VerifyKind.ENV_BLOCKED
                    ? "搜索闭环（环境拦截标注）：" : "搜索闭环已验证：")
                    + verify.evidence
                    + "。当前页：" + bridge.lastActivity() + "，/guest snapshot 看结果控件。";
        }
        return log + "失败：搜索未闭环——" + (verify == null ? "提交后读不到控件树" : verify.evidence)
                + "。当前页：" + bridge.lastActivity()
                + "，先 /guest snapshot 确认是登录墙/隐私弹窗/自绘结果页还是仍在搜索页。";
    }

    /** /浏览器 <网址或搜索词>（v0.4.11）：网址走 open_url，搜索词走 web_search。 */
    private static String browser(HarnessTools.Env env, String arg) throws Exception {
        if (arg.isEmpty()) return "用法：/浏览器 <网址或搜索词>（如 /浏览器 example.com 或 /浏览器 天气）";
        String pkg = ensureBrowserTarget(env);
        if (pkg == null) return env.provisionNotice;
        Map<String, Object> m = new LinkedHashMap<>();
        if (BrowserSkill.isUrlLike(arg)) { m.put("action", "open_url"); m.put("uri", arg); }
        else { m.put("action", "web_search"); m.put("text", arg); }
        return env.provisionNotice + HarnessTools.executeGuestAction(env, pkg, Json.write(m));
    }

    private static String ensureBrowserTarget(HarnessTools.Env env) {
        env.provisionNotice = "";
        com.lucian.agentcontainer.OfficialInstall.ChromeResult cr =
                com.lucian.agentcontainer.OfficialInstall.ensureChrome(env);
        if (cr.pkg == null) {
            env.provisionNotice = cr.error;
            return null;
        }
        env.provisionNotice = cr.notice;
        env.targetPkg = cr.pkg;
        env.store.updateSession(env.sessionId, null, null, cr.pkg, null);
        return cr.pkg;
    }

    private static String resolvePkg(HarnessTools.Env env, String arg) {
        if (arg.isEmpty()) return env.targetPkg.isEmpty() ? null : env.targetPkg;
        for (String p : GuestApps.knownPackages(env.ctx)) {
            if (p.equals(arg) || GuestApps.label(env.ctx, p).contains(arg)) return p;
        }
        // v0.4.5：适配表五 App 按名称/包名也可解析（即使容器内列表未刷新）
        for (AppAdapters.Adapter a : AppAdapters.all()) {
            if (a.pkg.equals(arg) || a.name.contains(arg) || arg.contains(a.name)) return a.pkg;
        }
        return null;
    }
}
