package com.lucian.agentcontainer.agent;

/**
 * Agent 规划循环状态机（纯 Java，接口注入，JVM 可用 fake 模型/fake 控件树测试）。
 * 每步：读控件树 → 模型规划一个 JSON 动作 → 危险确认 → 执行 → 回读验证 → 下一步。
 * 上限：最大步数、总超时、连续失败重规划上限；可中途停止。
 */
public final class AgentLoop {
    public interface Model {
        /** 返回模型原始输出（应含一个 JSON 动作对象）。prompt 含指令、历史、控件树、动作目录。 */
        String plan(String prompt) throws Exception;
    }
    public interface Controller {
        /** 当前页面快照文本（控件树压缩文本 + 页面名）；读不到须如实说明，不要编造。 */
        String snapshot() throws Exception;
        /** 执行动作，返回结果说明；失败抛异常或返回以「失败」开头。targetTextOut[0] 回填目标控件文字供危险判定（执行前由 peekTarget 提供）。 */
        String execute(Action a) throws Exception;
        /** 执行前窥探目标控件文字（危险判定用），无则空串。 */
        default String peekTarget(Action a) { return ""; }
    }
    public interface Confirmer { boolean confirm(Action a, String targetText); }
    public interface Logger { void log(String line); }

    public static final class Config {
        public int maxSteps = 25;
        public long timeoutMs = 5 * 60 * 1000L;
        public int maxConsecutiveFailures = 3;
        public long stepDelayMs = 600;
    }

    public enum Outcome { FINISHED, MAX_STEPS, TIMEOUT, STOPPED, FAILED, REJECTED }

    private final Model model;
    private final Controller controller;
    private final Confirmer confirmer;
    private final Logger logger;
    private final Config config;
    private volatile boolean stopped;

    public AgentLoop(Model m, Controller c, Confirmer cf, Logger lg, Config cfg) {
        model = m; controller = c; confirmer = cf; logger = lg; config = cfg == null ? new Config() : cfg;
    }

    public void stop() { stopped = true; }

    public Outcome run(String instruction, String targetPkg, String catalogText) {
        long deadline = System.currentTimeMillis() + config.timeoutMs;
        StringBuilder history = new StringBuilder();
        int failures = 0;
        logger.log("Agent 开始：目标=" + targetPkg + " 指令=" + instruction);
        for (int step = 1; step <= config.maxSteps; step++) {
            if (stopped) { logger.log("Agent 已被用户停止"); return Outcome.STOPPED; }
            if (System.currentTimeMillis() > deadline) { logger.log("Agent 超时停止"); return Outcome.TIMEOUT; }
            String snapshot;
            try {
                snapshot = controller.snapshot();
            } catch (Exception e) {
                snapshot = "（控件树读取失败：" + e.getMessage() + "）";
                logger.log("第" + step + "步读控件树失败：" + e.getMessage());
            }
            String prompt = buildPrompt(instruction, targetPkg, catalogText, history.toString(), snapshot, step);
            Action action;
            try {
                String raw = model.plan(prompt);
                action = Action.parse(raw);
            } catch (Exception e) {
                failures++;
                logger.log("第" + step + "步规划失败（" + failures + "/" + config.maxConsecutiveFailures + "）：" + e.getMessage());
                history.append("规划失败：").append(e.getMessage()).append('\n');
                if (failures >= config.maxConsecutiveFailures) { logger.log("连续规划失败达上限，停止"); return Outcome.FAILED; }
                continue;
            }
            logger.log("第" + step + "步动作：" + action.describe());
            if ("finish".equals(action.type)) {
                logger.log("Agent 完成：" + (action.summary.isEmpty() ? action.reason : action.summary));
                return Outcome.FINISHED;
            }
            String targetText = "";
            try { targetText = controller.peekTarget(action); } catch (Exception ignored) {}
            if (action.isDangerous(targetText)) {
                logger.log("危险动作待确认：" + action.describe() + " 目标=" + targetText);
                boolean ok = confirmer != null && confirmer.confirm(action, targetText);
                if (!ok) {
                    logger.log("用户拒绝危险动作，停止：" + action.describe());
                    history.append("用户拒绝了危险动作 ").append(action.describe()).append('\n');
                    return Outcome.REJECTED;
                }
                logger.log("用户已确认危险动作");
            }
            String result;
            try {
                result = controller.execute(action);
            } catch (Exception e) {
                result = "失败：" + e.getMessage();
            }
            logger.log("第" + step + "步结果：" + Node.clip(result, 300));
            history.append("步骤").append(step).append(' ').append(action.describe())
                    .append(" -> ").append(Node.clip(result, 200)).append('\n');
            if (result != null && result.startsWith("失败")) {
                failures++;
                if (failures >= config.maxConsecutiveFailures) { logger.log("连续执行失败达上限，停止重规划"); return Outcome.FAILED; }
            } else {
                failures = 0;
            }
            if (config.stepDelayMs > 0) {
                try { Thread.sleep(config.stepDelayMs); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return Outcome.STOPPED; }
            }
        }
        logger.log("达到最大步数 " + config.maxSteps + "，停止");
        return Outcome.MAX_STEPS;
    }

    static String buildPrompt(String instruction, String targetPkg, String catalog, String history, String snapshot, int step) {
        return "你是一个手机容器内的自动化 Agent。目标 App 包名：" + targetPkg + "\n"
                + com.lucian.agentcontainer.harness.AppAdapters.promptFor(targetPkg)
                + "用户指令：" + instruction + "\n"
                + "当前是第 " + step + " 步。\n\n"
                + "动作目录（可 open_page 打开的页面/组件）：\n" + (catalog == null || catalog.isEmpty() ? "（无）" : catalog) + "\n\n"
                + "已执行历史：\n" + (history.isEmpty() ? "（无）" : history) + "\n"
                + "当前页面控件树（#编号 控件类型 id= text= [可点/可输入/可滑动] bounds）：\n" + snapshot + "\n\n"
                + "只输出一个 JSON 对象，不要解释。可用动作：\n"
                + "{\"action\":\"open_app\"} 打开目标App\n"
                + "{\"action\":\"open_page\",\"page\":\"完整Activity类名或深链接URI\"}\n"
                + "{\"action\":\"click\",\"index\":控件编号} 或 {\"action\":\"click\",\"text\":\"控件文字\"} 或 {\"action\":\"click\",\"id\":\"资源id\"}\n"
                + "{\"action\":\"input\",\"index\":控件编号,\"text\":\"要输入的内容\"}\n"
                + "{\"action\":\"swipe\",\"direction\":\"up|down|left|right\"}\n"
                + "{\"action\":\"back\"} {\"action\":\"wait\",\"ms\":1000}\n"
                + "{\"action\":\"send_broadcast\",\"text\":\"广播action\",\"component\":\"包名/类名(可选)\",\"extras\":{\"k\":\"v\"}}\n"
                + "{\"action\":\"call_provider\",\"op\":\"query|insert|update|delete|call\",\"uri\":\"content://...\",\"values\":{\"列\":\"值\"},\"where\":\"选择条件\"}\n"
                + "{\"action\":\"grant_permission\",\"permission\":\"android.permission.XXX\"}\n"
                + "{\"action\":\"list_guest_dir\",\"path\":\"相对客人数据目录的路径\"} {\"action\":\"read_guest_file\",\"path\":\"相对路径\"}\n"
                + "{\"action\":\"finish\",\"summary\":\"完成总结\"}\n"
                + "每个动作可带 \"reason\":\"理由\"。优先用控件 index。控件树读不到时先 open_app 或 wait，不要编造控件。\n"
                + GuestHeal.PROMPT_RULES;
    }
}
