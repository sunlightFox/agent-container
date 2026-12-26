package com.lucian.agentcontainer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.ApplicationInfo;
import com.lucian.agentcontainer.harness.ClonePickerLogic;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 克隆选择器（v0.4.17，Main/Agent 共用）：候选后台加载+加载中提示，
 * 不再主线程同步 loadLabel/查状态导致对话框迟迟不弹出；异常明示，
 * 空候选明示原因，已选计数实时显示在按钮上。
 */
public final class ClonePickerDialog {
    private ClonePickerDialog() {}

    public static void show(Activity act, Consumer<List<ApplicationInfo>> onClone,
                            Consumer<String> toast) {
        AlertDialog loading = new AlertDialog.Builder(act)
                .setTitle("克隆手机已装应用")
                .setMessage("正在读取手机已装应用…")
                .setCancelable(true)
                .show();
        new Thread(() -> {
            try {
                long t0 = System.currentTimeMillis();
                List<ApplicationInfo> candidates = GuestApps.cloneCandidates(act);
                Set<String> already = GuestApps.inContainerPackages(act);
                Set<String> retryable = new HashSet<>();
                List<String> labels = new ArrayList<>();
                List<String> pkgs = new ArrayList<>();
                for (ApplicationInfo a : candidates) {
                    pkgs.add(a.packageName);
                    String label;
                    try { label = String.valueOf(a.loadLabel(act.getPackageManager())); }
                    catch (Throwable e) { label = a.packageName; }
                    labels.add(label);
                    if (already.contains(a.packageName)
                            && GuestApps.cloneRetryable(act, a.packageName))
                        retryable.add(a.packageName);
                }
                List<ClonePickerLogic.Row> rows =
                        ClonePickerLogic.buildRows(labels, pkgs, already, retryable);
                AppLog.log("[ClonePicker] 候选 " + rows.size() + " 个，已在容器 "
                        + already.size() + "，加载耗时 "
                        + (System.currentTimeMillis() - t0) + "ms");
                act.runOnUiThread(() -> {
                    loading.dismiss();
                    if (act.isFinishing() || act.isDestroyed()) return;
                    if (rows.isEmpty()) {
                        new AlertDialog.Builder(act)
                                .setTitle("克隆手机已装应用")
                                .setMessage(ClonePickerLogic.decide(rows).message)
                                .setPositiveButton("知道了", null)
                                .show();
                        return;
                    }
                    String[] items = new String[rows.size()];
                    boolean[] checked = new boolean[rows.size()];
                    for (int i = 0; i < rows.size(); i++) {
                        items[i] = rows.get(i).display();
                        checked[i] = rows.get(i).checked;
                    }
                    AlertDialog dlg = new AlertDialog.Builder(act)
                            .setTitle("勾选要克隆进容器的应用（共 " + rows.size()
                                    + " 个，引用真机包不复制，未选不进）")
                            .setMultiChoiceItems(items, checked, (d, which, isChecked) -> {
                                rows.get(which).checked = isChecked;
                                checked[which] = isChecked;
                                ((AlertDialog) d).getButton(AlertDialog.BUTTON_POSITIVE)
                                        .setText("克隆所选（已选 "
                                                + ClonePickerLogic.checkedCount(rows) + "）");
                            })
                            .setPositiveButton("克隆所选（已选 "
                                    + ClonePickerLogic.checkedCount(rows) + "）", (d, w) -> {
                                ClonePickerLogic.Decision dec = ClonePickerLogic.decide(rows);
                                AppLog.log("克隆所选：" + dec.message);
                                if (dec.kind != ClonePickerLogic.DecisionKind.HAS_SELECTION) {
                                    toast.accept(dec.message);
                                    return;
                                }
                                List<ApplicationInfo> sel = new ArrayList<>();
                                for (ApplicationInfo a : candidates)
                                    if (dec.selected.contains(a.packageName)) sel.add(a);
                                toast.accept(dec.message);
                                onClone.accept(sel);
                            })
                            .setNegativeButton("取消", null)
                            .show();
                    dlg.getButton(AlertDialog.BUTTON_POSITIVE)
                            .setText("克隆所选（已选 "
                                    + ClonePickerLogic.checkedCount(rows) + "）");
                });
            } catch (Throwable e) {
                AppLog.log("[ClonePicker] 加载候选失败：" + e);
                act.runOnUiThread(() -> {
                    loading.dismiss();
                    if (!act.isFinishing() && !act.isDestroyed())
                        toast.accept("克隆选择器加载失败：" + e.getMessage()
                                + "。可重试，或改用从文件选择 APK 装入。");
                });
            }
        }, "clone-picker-load").start();
    }
}
