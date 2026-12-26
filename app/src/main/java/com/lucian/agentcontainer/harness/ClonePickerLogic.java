package com.lucian.agentcontainer.harness;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 克隆选择器纯逻辑（v0.4.17）：行构建与选择决策，Main/Agent 共用一份。
 * 旧版两份重复代码在主线程同步 loadLabel 排序+逐项查状态，App 多时
 * 对话框迟迟不弹出、异常无声；现行构建移后台，决策可单测。
 */
public final class ClonePickerLogic {
    private ClonePickerLogic() {}

    public static final class Row {
        public String label = "";
        public String pkg = "";
        public boolean already;
        public boolean retryable;
        public boolean checked;
        public String display() {
            return label + "（" + pkg + "）"
                    + (already ? (retryable ? " · 已在容器（上次失败，可勾选重试）"
                                            : " · 已在容器") : "");
        }
    }

    /** labels 与 pkgs 等长（label 已预计算，排序在调用方按 label 做一次）。 */
    public static List<Row> buildRows(List<String> labels, List<String> pkgs,
                                      Set<String> already, Set<String> retryable) {
        List<Row> out = new ArrayList<>();
        if (pkgs == null) return out;
        for (int i = 0; i < pkgs.size(); i++) {
            Row r = new Row();
            r.pkg = pkgs.get(i);
            r.label = labels != null && i < labels.size() && labels.get(i) != null
                    && !labels.get(i).isEmpty() ? labels.get(i) : r.pkg;
            r.already = already != null && already.contains(r.pkg);
            r.retryable = retryable != null && retryable.contains(r.pkg);
            r.checked = r.already; // 已在容器预勾（标注明示），新应用由用户勾选
            out.add(r);
        }
        return out;
    }

    public enum DecisionKind { EMPTY_CANDIDATES, NO_SELECTION, ALL_ALREADY, HAS_SELECTION }

    public static final class Decision {
        public DecisionKind kind;
        public final List<String> selected = new ArrayList<>();
        public int checkedCount;
        public int skippedAlready;
        public String message = "";
    }

    public static Decision decide(List<Row> rows) {
        Decision d = new Decision();
        if (rows == null || rows.isEmpty()) {
            d.kind = DecisionKind.EMPTY_CANDIDATES;
            d.message = "没有可克隆的应用：手机上未找到可克隆的已装应用"
                    + "（或包可见性受限）。可改用「从文件选择 APK 装入」。";
            return d;
        }
        for (Row r : rows) {
            if (!r.checked) continue;
            d.checkedCount++;
            if (!r.already || r.retryable) d.selected.add(r.pkg);
            else d.skippedAlready++;
        }
        if (d.checkedCount == 0) {
            d.kind = DecisionKind.NO_SELECTION;
            d.message = "未勾选应用，未克隆任何 App（共 " + rows.size()
                    + " 个可克隆，请先勾选再点克隆所选）";
        } else if (d.selected.isEmpty()) {
            d.kind = DecisionKind.ALL_ALREADY;
            d.message = "所选 " + d.skippedAlready + " 个应用已在容器，未重复克隆";
        } else {
            d.kind = DecisionKind.HAS_SELECTION;
            d.message = "将克隆 " + d.selected.size() + " 个应用"
                    + (d.skippedAlready > 0 ? "（跳过已在容器 " + d.skippedAlready + " 个）" : "");
        }
        return d;
    }

    public static int checkedCount(List<Row> rows) {
        int n = 0;
        if (rows != null) for (Row r : rows) if (r.checked) n++;
        return n;
    }
}
