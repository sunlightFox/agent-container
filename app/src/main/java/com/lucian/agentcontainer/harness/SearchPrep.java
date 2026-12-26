package com.lucian.agentcontainer.harness;

import com.lucian.agentcontainer.agent.Node;

import java.util.ArrayList;
import java.util.List;

/**
 * v0.4.16 已采用（原 v057 预案，物理机证据校准后合入）：淘宝搜索链路纯逻辑 v2。
 * AppAdapters.findEditable/editableContains/findSubmitButton 已改调本类 v2，
 * LocalCommands.search 用 verifyV2 + 全局截止。
 *
 * 修的现状问题（v0.4.15 代码审查）：
 * 1) AppAdapters.findEditable 伪输入框基础分 6 + search id 4 = 13，
 *    高于真 EditText（类 4 + search id 4 + 宽 2 + 顶部 1 = 11）：
 *    真点伪输入框进编辑态后轮询 findEditable 仍返回伪输入框，
 *    LocalCommands 的 real.editable 判定永远不成立，输入仍落伪框。
 * 2) 伪输入框判定硬要求 bounds 非零/高≥24/y<600px：稀疏树
 *    bounds 全 0（54 控件实测）时伪框被拒；y<600 是像素硬编码，
 *    高密度屏搜索栏可超 600px。
 * 3) 搜索流程无全局截止：入口轮询 8 + 三段×(1+6) + 伪框 6 +
 *    回显/重输 + 结果 9 ≈ 48 次 snapshot，每次 snapshot 内层又等
 *    首帧 4.2s、socket 超时 15s、失败自愈重拉 25s，嵌套相乘
 *    可占远程线程数分钟且无上限。
 * 4) verifySearchResults 只看文字：结果特征≥3 无关键词也判闭环
 *    （首页「全部/为你推荐/价格」可误闭环）；不看 Activity 迁移，
 *    提交后回 Welcome 首页与仍在搜索页不区分。
 * 5) findSubmitButton 通用「确定/前往」且取第一个「搜索」可点节点，
 *    可能点到页眉/建议词；editableContains 以 id 含 edit 判回显，
 *    编辑按钮类节点可假回显。
 */
public final class SearchPrep {
    private SearchPrep() {}

    // ---------- 输入框选择 v2 ----------

    static boolean isPseudo(Node n) {
        if (n == null || n.editable || !n.visible || !n.enabled || !n.clickable) return false;
        String id = n.id == null ? "" : n.id.toLowerCase();
        // searchEdit 精确形态，或 id 同时含 search 与 edit；bounds 全 0
        // （未布局稀疏树）不再一票否决，改由调用方等布局或真点坐标兜底。
        return id.equals("searchedit") || (id.contains("search") && id.contains("edit"));
    }

    static boolean looksSecret(Node n) {
        String id = n.id == null ? "" : n.id.toLowerCase();
        String t = (n.text == null ? "" : n.text) + (n.desc == null ? "" : n.desc);
        return id.contains("password") || id.contains("pwd") || id.contains("otp")
                || id.contains("captcha") || t.contains("验证码") || t.contains("密码");
    }

    /**
     * 选输入框：真 EditText 恒在伪输入框之上（分层，不拼总分）；
     * 层内按 id 含 search、desc/hint 含搜索、宽度、相对顶部位置评分。
     * rootH 为根节点高（px），0 表示未知则跳过位置分（不再硬编码 600px）。
     */
    public static Node findEditableV2(Node root) {
        if (root == null) return null;
        List<Node> flat = new ArrayList<>();
        flatten(root, flat);
        int rootH = root.bounds == null ? 0 : root.bounds[3] - root.bounds[1];
        Node bestReal = null, bestPseudo = null;
        int bestRealScore = -1, bestPseudoScore = -1;
        for (Node n : flat) {
            if (!n.visible || !n.enabled || looksSecret(n)) continue;
            boolean pseudo = isPseudo(n);
            if (!n.editable && !pseudo) continue;
            int score = 0;
            String id = n.id == null ? "" : n.id.toLowerCase();
            if (id.contains("search")) score += 4;
            String d = (n.desc == null ? "" : n.desc) + (n.text == null ? "" : n.text);
            if (d.contains("搜索")) score += 3;
            int w = n.bounds == null ? 0 : n.bounds[2] - n.bounds[0];
            int h = n.bounds == null ? 0 : n.bounds[3] - n.bounds[1];
            if (w > 200) score += 2; else if (w > 0 && w < 60) score -= 2;
            if (h > 0 && h < 24) score -= 2;
            if (rootH > 0 && n.bounds != null && n.bounds[1] >= 0
                    && n.bounds[1] < rootH / 3) score += 1;
            if (n.editable) {
                if (n.cls != null && n.cls.contains("EditText")) score += 4;
                if (score > bestRealScore) { bestRealScore = score; bestReal = n; }
            } else if (score > bestPseudoScore) {
                bestPseudoScore = score; bestPseudo = n;
            }
        }
        return bestReal != null ? bestReal : bestPseudo;
    }

    /** 回显判定 v2：只认真输入框或 searchEdit 伪框，不认任意 id 含 edit 的节点。 */
    public static boolean editableContainsV2(Node root, String keyword) {
        if (root == null || keyword == null || keyword.isEmpty()) return false;
        List<Node> flat = new ArrayList<>();
        flatten(root, flat);
        for (Node n : flat) {
            if (n.text != null && n.text.contains(keyword)
                    && (n.editable || isPseudo(n))) return true;
        }
        return false;
    }

    // ---------- 提交按钮 v2 ----------

    /** 提交按钮：id 含 submit/search_btn 优先；文字精确「搜索」次之；
     *  排除输入框本身与 id 含 edit/entry 的页眉入口；不再认「确定/前往」。 */
    public static Node findSubmitV2(Node root) {
        if (root == null) return null;
        List<Node> flat = new ArrayList<>();
        flatten(root, flat);
        for (Node n : flat) {
            if (!n.visible || !n.clickable || n.editable || isPseudo(n)) continue;
            String id = n.id == null ? "" : n.id.toLowerCase();
            if (id.contains("submit") || id.contains("search_btn")
                    || id.contains("searchbtn") || id.contains("btn_search")) return n;
        }
        for (Node n : flat) {
            if (!n.visible || !n.clickable || n.editable || isPseudo(n)) continue;
            String id = n.id == null ? "" : n.id.toLowerCase();
            if (id.contains("edit") || id.contains("entry")) continue;
            String t = n.text == null ? "" : n.text.trim();
            String d = n.desc == null ? "" : n.desc.trim();
            if (t.equals("搜索") || t.equals("搜 索") || d.equals("搜索")) return n;
        }
        return null;
    }

    // ---------- 结果验证 v2（带 Activity 迁移） ----------

    public enum VerifyKind { CLOSED, ENV_BLOCKED, HOME_RETURNED, STILL_SEARCH, UNKNOWN }

    public static final class Verify {
        public final VerifyKind kind;
        public final String evidence;
        Verify(VerifyKind k, String e) { kind = k; evidence = e; }
        public boolean ok() { return kind == VerifyKind.CLOSED || kind == VerifyKind.ENV_BLOCKED; }
    }

    /**
     * @param homeActivity 提交前首页 Activity 名（回首页判定用）
     * @param activity     当前 Activity 名
     * 规则：MTOP 拦截照旧标注闭环；回首页且无结果特征 = HOME_RETURNED
     * （提交落伪框/被吞的典型形态，不再与「仍在搜索页」混报）；
     * 闭环须关键词命中且特征≥2，或特征≥3 且 Activity 已离开首页/搜索页；
     * 只有回显 = STILL_SEARCH。
     */
    public static Verify verifyV2(Node root, String keyword,
                                  String homeActivity, String activity) {
        if (root == null) return new Verify(VerifyKind.UNKNOWN, "提交后读不到控件树");
        List<String> texts = root.collectTexts();
        boolean keywordHit = false;
        if (keyword != null && !keyword.isEmpty()) {
            for (String t : texts) if (t.contains(keyword)) { keywordHit = true; break; }
        }
        List<String> markers = new ArrayList<>();
        for (String m : AppAdapters.RESULT_MARKERS) {
            for (String t : texts) if (t.trim().equals(m)) { markers.add(m); break; }
        }
        // v0.4.16 结构特征：淘宝 SRP 结果页筛选 tab 可能自绘不在树里，
        // 但 libsf_srp_list 容器与商品卡（M3ListContainer/进店）是
        // 结果页硬特征（物理机实测关键词已回显、商品卡满屏却判未闭环）。
        List<Node> flat = new ArrayList<>();
        flatten(root, flat);
        List<String> structural = new ArrayList<>();
        int cards = 0, shops = 0;
        for (Node n : flat) {
            String id = n.id == null ? "" : n.id.toLowerCase();
            if (id.contains("srp_list") && !structural.contains("srp_list")) structural.add("srp_list");
            if (n.cls != null && n.cls.contains("M3ListContainer")) cards++;
            String d = n.desc == null ? "" : n.desc;
            if (d.contains("进店")) shops++;
        }
        if (cards >= 3) structural.add("商品卡x" + cards);
        if (shops >= 3) structural.add("进店x" + shops);
        String mtop = AppAdapters.detectMtopBlock(texts);
        if (mtop != null && (keywordHit || markers.size() >= 1)) {
            return new Verify(VerifyKind.ENV_BLOCKED,
                    "已提交到结果请求但被 " + mtop + " 签名/环境拦截（标注闭环）");
        }
        boolean backHome = activity != null && !activity.isEmpty()
                && activity.equals(homeActivity);
        // 首页天然带「全部/为你推荐/价格」等特征，特征数不能赦免回首页
        if (backHome) {
            return new Verify(VerifyKind.HOME_RETURNED,
                    "提交后回到首页 " + activity + " 且无结果特征（特征 "
                            + String.join("/", markers)
                            + "）：输入多半落伪输入框被标签覆盖或提交被吞，未闭环");
        }
        if (keywordHit && (markers.size() >= 2 || structural.size() >= 2)) {
            return new Verify(VerifyKind.CLOSED,
                    "关键词「" + keyword + "」在结果页，特征 "
                            + String.join("/", markers)
                            + (structural.isEmpty() ? "" : " 结构:" + String.join("/", structural)));
        }
        if (structural.size() >= 3 && !backHome) {
            return new Verify(VerifyKind.CLOSED,
                    "结果页结构特征 " + String.join("/", structural) + "（关键词可能自绘）");
        }
        if (markers.size() >= 3 && !backHome) {
            return new Verify(VerifyKind.CLOSED,
                    "结果页特征 " + String.join("/", markers) + "（标题可能自绘）");
        }
        if (keywordHit) {
            return new Verify(VerifyKind.STILL_SEARCH,
                    "只有关键词回显、结果特征不足（" + String.join("/", markers)
                            + "），可能仍在搜索页/建议下拉");
        }
        return new Verify(VerifyKind.UNKNOWN,
                "关键词与结果特征均未出现（特征 " + String.join("/", markers) + "）");
    }

    // ---------- 轮询预算（全局截止，防嵌套相乘） ----------

    /** 搜索全流程全局截止（ms）：远程线程占用上限，超限如实报卡点阶段。 */
    public static final long SEARCH_DEADLINE_MS = 150_000;
    /** 单阶段 snapshot 上限（入口/每段点击/伪框编辑态/结果各一份）。 */
    public static final int STAGE_MAX_SNAPSHOTS = 6;

    public enum PollDecision { CONTINUE, STOP_DEADLINE, STOP_STAGE_CAP, STOP_STALE_TREE }

    /**
     * 阶段轮询决策。boundsZeroRatio 高（未布局稀疏树）且连续两轮无变化
     * 时停轮询报布局未就绪，不空转等满；心跳停滞（>12s）同样停，
     * 交上层报 ANR/冻结归因而非继续压 guest 主线程。
     * @param elapsedMs      全流程已耗时
     * @param stageAttempts  本阶段已 snapshot 次数
     * @param boundsZeroRatio 本轮 bounds 全 0 节点占比 0..1
     * @param treeChanged    本轮与上轮控件签名是否变化
     * @param mainBeatAgeMs  guest 主线程心跳年龄，-1 未知
     */
    public static PollDecision pollDecision(long elapsedMs, int stageAttempts,
                                            double boundsZeroRatio, boolean treeChanged,
                                            long mainBeatAgeMs) {
        if (elapsedMs >= SEARCH_DEADLINE_MS) return PollDecision.STOP_DEADLINE;
        if (stageAttempts >= STAGE_MAX_SNAPSHOTS) return PollDecision.STOP_STAGE_CAP;
        if (mainBeatAgeMs > 12_000) return PollDecision.STOP_STALE_TREE;
        if (boundsZeroRatio > 0.8 && !treeChanged && stageAttempts >= 2) {
            return PollDecision.STOP_STALE_TREE;
        }
        return PollDecision.CONTINUE;
    }

    /** bounds 全 0 节点占比（稀疏未布局树识别；54 控件 bounds 0 形态）。 */
    public static double boundsZeroRatio(Node root) {
        if (root == null) return 1.0;
        List<Node> flat = new ArrayList<>();
        flatten(root, flat);
        if (flat.isEmpty()) return 1.0;
        int zero = 0;
        for (Node n : flat) {
            if (n.bounds == null || (n.bounds[0] == 0 && n.bounds[1] == 0
                    && n.bounds[2] == 0 && n.bounds[3] == 0)) zero++;
        }
        return (double) zero / flat.size();
    }

    private static void flatten(Node n, List<Node> out) {
        out.add(n);
        for (Node c : n.children) flatten(c, out);
    }
}
