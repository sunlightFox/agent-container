package com.lucian.agentcontainer;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.WallpaperManager;
import android.content.ClipData;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.lucian.agentcontainer.harness.Scheduler;
import com.lucian.agentcontainer.harness.SessionLogic;
import com.lucian.agentcontainer.harness.Store;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.List;

/**
 * 桌面外观跟随本机：壁纸/深浅色/图标网格/Dock/搜索栏/状态与导航栏配色；
 * 取消自动镜像全部 App——App 须用户勾选多选才引用克隆（不复制），未选不进，
 * 也可文件装入；Agent 常驻。长按菜单、拖动排序/建文件夹/Dock。
 */
public class MainActivity extends Activity {
    private Store store;
    private SessionLogic.Layout layout;
    private GridLayout grid;
    private LinearLayout dock;
    private ImageView wallpaperView;
    private View shadeView;
    private EditText searchBox;
    private String searchQuery = "";
    private SessionLogic.Layout lastLay;
    private java.util.Map<String, String> lastLabels;
    private java.util.Map<String, Drawable> lastIcons;
    private java.util.Map<String, com.lucian.agentcontainer.harness.GuestState.Entry> lastStates;
    private TextView clock;
    private String dragItem;
    private boolean dragDropped;
    // v0.4.10 主进程 ANR/残留页：refresh 全异步 + 世代号防旧结果覆盖新页
    private int refreshGen;
    private boolean refreshRunning;
    private boolean refreshPending;
    private String lastRenderSignature = "";

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        AppLog.init(this);
        store = Store.get(this);
        Scheduler.armAll(this);
        buildUi();
        AppLog.log("v0.4 桌面已打开（ROM=" + romName() + "）");
    }

    @Override protected void onResume() {
        super.onResume();
        applyHostLook(); // 壁纸/深浅色跟随本机，回来即刷新
        refresh();
    }

    /** 外观跟随本机：壁纸、深浅色、网格列数、状态/导航栏配色。 */
    private void applyHostLook() {
        boolean dark = com.lucian.agentcontainer.harness.DesktopLook.isDark(
                getResources().getConfiguration().uiMode);
        com.lucian.agentcontainer.harness.DesktopLook.Palette pal =
                com.lucian.agentcontainer.harness.DesktopLook.palette(dark);
        if (wallpaperView != null) {
            try {
                Drawable d = WallpaperManager.getInstance(this).getDrawable();
                if (d != null) wallpaperView.setImageDrawable(d);
            } catch (Exception ignored) {}
        }
        if (shadeView != null) shadeView.setBackgroundColor(pal.shadeArgb);
        if (dock != null) dock.setBackground(Ui.round(pal.dockArgb, 26, this));
        if (searchBox != null) {
            searchBox.setBackground(Ui.round(pal.searchArgb, 24, this));
            searchBox.setTextColor(pal.textArgb);
            searchBox.setHintTextColor(pal.subTextArgb);
        }
        if (grid != null) {
            int widthDp = getResources().getConfiguration().screenWidthDp;
            grid.setColumnCount(
                    com.lucian.agentcontainer.harness.DesktopLook.gridColumns(widthDp));
        }
        try {
            getWindow().setStatusBarColor(android.graphics.Color.TRANSPARENT);
            getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);
            int flags = getWindow().getDecorView().getSystemUiVisibility();
            flags |= View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if (pal.lightStatusBar) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            else flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            getWindow().getDecorView().setSystemUiVisibility(flags);
        } catch (Exception ignored) {}
    }

    @Override protected void onPause() {
        // v0.4.10 残留页：离开桌面后旧 refresh 结果作废，不覆盖新页
        refreshGen++;
        super.onPause();
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        ImageView wallpaper = new ImageView(this);
        wallpaperView = wallpaper;
        wallpaper.setScaleType(ImageView.ScaleType.CENTER_CROP);
        boolean hasWallpaper = false;
        try {
            Drawable d = WallpaperManager.getInstance(this).getDrawable();
            if (d != null) { wallpaper.setImageDrawable(d); hasWallpaper = true; }
        } catch (Exception ignored) {}
        if (!hasWallpaper) {
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{Color.rgb(24, 32, 54), Color.rgb(58, 44, 92), Color.rgb(16, 60, 66)});
            wallpaper.setImageDrawable(g);
        }
        root.addView(wallpaper, new FrameLayout.LayoutParams(-1, -1));
        View shade = new View(this);
        shadeView = shade;
        shade.setBackgroundColor(Color.argb(46, 0, 0, 0));
        root.addView(shade, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout col = Ui.col(this);
        col.setPadding(Ui.dp(this, 18), Ui.dp(this, 14), Ui.dp(this, 18), Ui.dp(this, 10));

        LinearLayout status = Ui.row(this);
        clock = Ui.text(this, "", 15, Color.WHITE, true);
        status.addView(clock);
        View spacer = new View(this);
        status.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1));
        TextView right = Ui.text(this, romName() + "  ·  电量 " + batteryPct() + "%", 12, Color.argb(220, 255, 255, 255), false);
        status.addView(right);
        col.addView(status, Ui.lpw(this, 0));

        TextView hint = Ui.text(this, "容器桌面 · 勾选克隆才进容器 · 长按图标菜单 · 长按空白装入", 11, Color.argb(190, 255, 255, 255), false);
        col.addView(hint, Ui.lpw(this, 6));

        searchBox = new EditText(this);
        searchBox.setHint("搜索容器内应用");
        searchBox.setSingleLine(true);
        searchBox.setTextSize(14);
        searchBox.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 10));
        searchBox.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            public void onTextChanged(CharSequence c, int a, int b, int d) {
                searchQuery = c == null ? "" : c.toString();
                if (lastLay != null) renderDesktop(lastLay, lastLabels, lastIcons, lastStates);
            }
            public void afterTextChanged(android.text.Editable e) {}
        });
        col.addView(searchBox, Ui.lpw(this, 8));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        grid = new GridLayout(this);
        grid.setColumnCount(4);
        grid.setPadding(0, Ui.dp(this, 18), 0, Ui.dp(this, 12));
        scroll.addView(grid, new ScrollView.LayoutParams(-1, -2));
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        scroll.setOnLongClickListener(v -> { emptyMenu(); return true; });

        dock = Ui.row(this);
        dock.setGravity(Gravity.CENTER);
        dock.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        dock.setBackground(Ui.round(Color.argb(70, 255, 255, 255), 26, this));
        col.addView(dock, Ui.lpw(this, 4));
        dock.setOnDragListener((v, e) -> {
            if (e.getAction() == DragEvent.ACTION_DROP && dragItem != null
                    && !SessionLogic.Layout.isFolder(dragItem)) {
                layout.toDock(dragItem);
                saveLayout(); dragDropped = true; refresh();
                return true;
            }
            return e.getAction() != DragEvent.ACTION_DRAG_ENDED;
        });

        View gesture = new View(this);
        gesture.setBackground(Ui.round(Color.argb(200, 255, 255, 255), 2, this));
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(Ui.dp(this, 120), Ui.dp(this, 4));
        gp.gravity = Gravity.CENTER_HORIZONTAL;
        gp.topMargin = Ui.dp(this, 8);
        col.addView(gesture, gp);

        root.addView(col, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    /**
     * 桌面刷新（v0.4.10 主进程 ANR 两次残留页根除）：旧版 onResume 主线程
     * 同步 knownPackages（引擎 IPC+APK 解析）+ 每 cell label/icon/states
     * （states 每 cell 一次 SQLite 查询）+ saveLayout 写库，12 App 测完
     * 回桌面 ANR；且旧 refresh 结果可能覆盖新页（残留页）。
     * 现：后台线程算 installed/layout/label/icon/states，世代号校验后
     * 才回主线程渲染；签名不变跳过重建；并发 refresh 合并。
     */
    private void refresh() {
        if (grid == null) return;
        clock.setText(new java.text.SimpleDateFormat("HH:mm  M月d日 EEEE", java.util.Locale.CHINA)
                .format(new java.util.Date()));
        if (refreshRunning) { refreshPending = true; return; }
        refreshRunning = true;
        final int gen = ++refreshGen;
        new Thread(() -> {
            try {
                List<String> installed = GuestApps.knownPackages(this);
                SessionLogic.Layout lay = new SessionLogic.Layout();
                for (String it : store.kv("desktop_layout", "").split("\n"))
                    if (!it.isEmpty()) lay.items.add(it);
                for (String it : store.kv("desktop_dock", "").split("\n"))
                    if (!it.isEmpty()) lay.dock.add(it);
                lay.syncInstalled(installed);
                java.util.Map<String, String> labels = new java.util.HashMap<>();
                java.util.Map<String, Drawable> icons = new java.util.HashMap<>();
                for (String item : lay.items) {
                    if (!SessionLogic.Layout.isFolder(item)) {
                        labels.put(item, GuestApps.label(this, item));
                        icons.put(item, GuestApps.icon(this, item));
                    }
                }
                for (String pkg : lay.dock) {
                    labels.put(pkg, GuestApps.label(this, pkg));
                    icons.put(pkg, GuestApps.icon(this, pkg));
                }
                java.util.Map<String, com.lucian.agentcontainer.harness.GuestState.Entry> states =
                        GuestApps.states(this);
                StringBuilder sig = new StringBuilder();
                sig.append(installed).append('|').append(lay.items).append('|')
                        .append(lay.dock).append('|');
                for (java.util.Map.Entry<String,
                        com.lucian.agentcontainer.harness.GuestState.Entry> e : states.entrySet()) {
                    sig.append(e.getKey()).append('=').append(e.getValue().state).append(';');
                }
                final String signature = sig.toString();
                runOnUiThread(() -> {
                    refreshRunning = false;
                    if (gen != refreshGen || isFinishing() || isDestroyed()) {
                        if (refreshPending) { refreshPending = false; refresh(); }
                        return;
                    }
                    layout = lay;
                    saveLayout();
                    if (!signature.equals(lastRenderSignature)) {
                        lastRenderSignature = signature;
                        renderDesktop(lay, labels, icons, states);
                    }
                    if (refreshPending) { refreshPending = false; refresh(); }
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    refreshRunning = false;
                    AppLog.log("桌面刷新失败：" + t.getMessage());
                });
            }
        }, "desktop-refresh").start();
    }

    private void renderDesktop(SessionLogic.Layout lay,
                               java.util.Map<String, String> labels,
                               java.util.Map<String, Drawable> icons,
                               java.util.Map<String,
                                       com.lucian.agentcontainer.harness.GuestState.Entry> states) {
        lastLay = lay; lastLabels = labels; lastIcons = icons; lastStates = states;
        grid.removeAllViews();
        grid.addView(cell("agent", "Agent", null, true, states)); // Agent 常驻
        for (String item : lay.items) {
            String label = SessionLogic.Layout.isFolder(item)
                    ? SessionLogic.Layout.folderName(item)
                    : labels.getOrDefault(item, item);
            if (!com.lucian.agentcontainer.harness.DesktopLook
                    .matchesSearch(label, item, searchQuery)) continue;
            grid.addView(cell(item, label, icons.get(item), false, states));
        }
        dock.removeAllViews();
        dock.setVisibility(lay.dock.isEmpty() ? View.GONE : View.VISIBLE);
        for (String pkg : lay.dock) {
            View c = cell(pkg, labels.getOrDefault(pkg, pkg), icons.get(pkg), false, states);
            dock.addView(c, new LinearLayout.LayoutParams(Ui.dp(this, 72), -2));
        }
    }

    private String labelOf(String item) {
        return SessionLogic.Layout.isFolder(item)
                ? SessionLogic.Layout.folderName(item) : GuestApps.label(this, item);
    }

    private Drawable iconOf(String item) {
        return SessionLogic.Layout.isFolder(item) ? null : GuestApps.icon(this, item);
    }

    private View cell(String item, String label, Drawable icon, boolean isAgent,
                      java.util.Map<String,
                              com.lucian.agentcontainer.harness.GuestState.Entry> states) {
        LinearLayout cell = Ui.col(this);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10));
        FrameLayout iconBox = new FrameLayout(this);
        int size = Ui.dp(this, 56);
        if (isAgent) {
            TextView star = Ui.text(this, "✦", 30, Color.WHITE, true);
            star.setGravity(Gravity.CENTER);
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{Color.rgb(99, 102, 241), Color.rgb(168, 85, 247), Color.rgb(236, 72, 153)});
            g.setCornerRadius(Ui.dp(this, romCorner()));
            star.setBackground(g);
            iconBox.addView(star, new FrameLayout.LayoutParams(size, size));
        } else if (SessionLogic.Layout.isFolder(item)) {
            TextView folder = Ui.text(this, "▦", 28, Color.WHITE, true);
            folder.setGravity(Gravity.CENTER);
            folder.setBackground(Ui.round(Color.argb(90, 255, 255, 255), romCorner(), this));
            iconBox.addView(folder, new FrameLayout.LayoutParams(size, size));
        } else {
            ImageView iv = new ImageView(this);
            if (icon != null) iv.setImageDrawable(icon);
            else iv.setImageResource(android.R.drawable.sym_def_app_icon);
            iv.setBackground(Ui.round(Color.argb(60, 255, 255, 255), romCorner(), this));
            iconBox.addView(iv, new FrameLayout.LayoutParams(size, size));
        }
        // v0.4.7 状态角标：装入失败✕/崩溃⚠/ABI警告!/转译⇄，长按菜单看原因
        if (!isAgent && !SessionLogic.Layout.isFolder(item)) {
            com.lucian.agentcontainer.harness.GuestState.Entry st = states == null ? null : states.get(item);
            if (st != null && st.state != com.lucian.agentcontainer.harness.GuestState.State.OK) {
                TextView badge = Ui.text(this, st.state.badge, 11, Color.WHITE, true);
                badge.setGravity(Gravity.CENTER);
                int bg = st.state == com.lucian.agentcontainer.harness.GuestState.State.INSTALL_FAILED
                        ? Color.rgb(220, 38, 38)
                        : st.state == com.lucian.agentcontainer.harness.GuestState.State.CRASHED
                        ? Color.rgb(234, 88, 12)
                        : st.state == com.lucian.agentcontainer.harness.GuestState.State.ABI_WARN
                        ? Color.rgb(202, 138, 4) : Color.rgb(37, 99, 235);
                badge.setBackground(Ui.round(bg, 9, this));
                int bs = Ui.dp(this, 18);
                FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(bs, bs);
                bp.gravity = Gravity.TOP | Gravity.END;
                iconBox.addView(badge, bp);
                cell.setContentDescription(label + "（" + st.state.label + "：" + st.reason + "）");
            }
        }
        cell.addView(iconBox, new LinearLayout.LayoutParams(size, size));
        TextView name = Ui.text(this, label, 12, Color.WHITE, false);
        name.setGravity(Gravity.CENTER);
        name.setShadowLayer(4, 0, 1, Color.argb(160, 0, 0, 0));
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams np = Ui.lpw(this, 5);
        cell.addView(name, np);

        GridLayout.LayoutParams gp = new GridLayout.LayoutParams();
        gp.width = 0;
        gp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        cell.setLayoutParams(gp);

        cell.setOnClickListener(v -> {
            v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90)
                    .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()).start();
            if (isAgent) startActivity(new Intent(this, AgentActivity.class));
            else if (SessionLogic.Layout.isFolder(item)) openFolder(item);
            else toast(GuestApps.launch(this, item));
        });
        if (!isAgent) {
            cell.setOnLongClickListener(v -> {
                dragItem = item;
                dragDropped = false;
                ClipData data = ClipData.newPlainText("item", item);
                v.startDragAndDrop(data, new View.DragShadowBuilder(v), item, 0);
                return true;
            });
            cell.setOnDragListener((v, e) -> {
                if (e.getAction() == DragEvent.ACTION_DROP && dragItem != null && !dragItem.equals(item)) {
                    float x = e.getX();
                    boolean center = x > v.getWidth() * 0.3f && x < v.getWidth() * 0.7f;
                    if (center && !SessionLogic.Layout.isFolder(dragItem)) {
                        if (SessionLogic.Layout.isFolder(item)) {
                            layout.items.remove(dragItem);
                            int idx = layout.items.indexOf(item);
                            java.util.List<String> inside = SessionLogic.Layout.folderPkgs(item);
                            if (!inside.contains(dragItem)) inside.add(dragItem);
                            layout.items.set(idx, SessionLogic.Layout.makeFolder(SessionLogic.Layout.folderName(item), inside));
                        } else {
                            promptFolderName(dragItem, item);
                            dragDropped = true;
                            return true;
                        }
                    } else {
                        layout.move(layout.items.indexOf(dragItem), layout.items.indexOf(item));
                    }
                    saveLayout(); dragDropped = true; refresh();
                    return true;
                }
                if (e.getAction() == DragEvent.ACTION_DRAG_ENDED) {
                    if (!dragDropped && dragItem != null) itemMenu(dragItem);
                    dragItem = null;
                    return true;
                }
                return true;
            });
        } else {
            cell.setOnLongClickListener(v -> { agentMenu(); return true; });
        }
        return cell;
    }

    private void promptFolderName(String a, String b) {
        EditText name = Ui.input(this, "文件夹名称", "文件夹");
        new AlertDialog.Builder(this).setTitle("新建文件夹").setView(name)
                .setPositiveButton("创建", (d, w) -> {
                    layout.dropIntoFolder(a, b);
                    for (int i = 0; i < layout.items.size(); i++) {
                        String it = layout.items.get(i);
                        if (SessionLogic.Layout.isFolder(it) && SessionLogic.Layout.folderPkgs(it).contains(a))
                            layout.items.set(i, SessionLogic.Layout.makeFolder(
                                    name.getText().toString().trim().isEmpty() ? "文件夹" : name.getText().toString().trim(),
                                    SessionLogic.Layout.folderPkgs(it)));
                    }
                    saveLayout(); refresh();
                })
                .setNegativeButton("取消", null).show();
    }

    private void openFolder(String folder) {
        List<String> pkgs = SessionLogic.Layout.folderPkgs(folder);
        String[] labels = new String[pkgs.size()];
        for (int i = 0; i < pkgs.size(); i++) labels[i] = GuestApps.label(this, pkgs.get(i));
        new AlertDialog.Builder(this).setTitle(SessionLogic.Layout.folderName(folder))
                .setItems(labels, (d, which) -> toast(GuestApps.launch(this, pkgs.get(which))))
                .setNeutralButton("解散文件夹", (d, w) -> {
                    layout.items.remove(folder);
                    layout.items.addAll(pkgs);
                    saveLayout(); refresh();
                })
                .setNegativeButton("关闭", null).show();
    }

    private void itemMenu(String item) {
        if (SessionLogic.Layout.isFolder(item)) { openFolder(item); return; }
        String pkg = item;
        String[] ops = {"打开", "让 Agent 控制此 App", "动作目录", "移到 Dock / 移出 Dock", "停止运行", "清除数据", "从容器移除（只删容器数据）"};
        com.lucian.agentcontainer.harness.GuestState.Entry st = GuestApps.states(this).get(pkg);
        String stateNote = st == null ? "" : "\n状态：" + st.state.label + " " + st.state.badge + " " + st.reason;
        new AlertDialog.Builder(this).setTitle(GuestApps.label(this, pkg) + GuestApps.versionSuffix(this, pkg) + stateNote)
                .setItems(ops, (d, which) -> {
                    switch (which) {
                        case 0: toast(GuestApps.launch(this, pkg)); break;
                        case 1: {
                            Intent i = new Intent(this, AgentActivity.class);
                            i.putExtra("target_pkg", pkg);
                            startActivity(i);
                            break;
                        }
                        case 2: catalogDialog(pkg); break;
                        case 3:
                            if (layout.dock.contains(pkg)) layout.fromDock(pkg); else layout.toDock(pkg);
                            saveLayout(); refresh();
                            break;
                        case 4: toast(Engine.stop(pkg)); break;
                        case 5: confirm("清除数据", "清除 " + GuestApps.label(this, pkg) + " 在容器内的数据？",
                                () -> toast(Engine.clearData(pkg))); break;
                        case 6: confirm("从容器移除", "从容器移除 " + GuestApps.label(this, pkg)
                                + "？只删容器内数据与引用记录，不动手机上的原 App。", () -> {
                            toast(Engine.uninstall(pkg));
                            GuestApps.removeGuestLocal(this, pkg);
                            refresh();
                        }); break;
                    }
                }).show();
    }

    private void agentMenu() {
        String[] ops = {"打开 Agent 聊天", "装入应用", "设置 · 权限 · 日志"};
        new AlertDialog.Builder(this).setTitle("Agent")
                .setItems(ops, (d, which) -> {
                    if (which == 0) startActivity(new Intent(this, AgentActivity.class));
                    else if (which == 1) installDialog();
                    else startActivity(new Intent(this, ManageActivity.class));
                }).show();
    }

    private void emptyMenu() {
        String[] ops = {"装入应用", "打开 Agent", "设置 · 权限 · 日志"};
        new AlertDialog.Builder(this).setTitle("桌面")
                .setItems(ops, (d, which) -> {
                    if (which == 0) installDialog();
                    else if (which == 1) startActivity(new Intent(this, AgentActivity.class));
                    else startActivity(new Intent(this, ManageActivity.class));
                }).show();
    }

    void installDialog() {
        String[] ops = {"从文件选择 APK 装入", "克隆手机已装应用", "装入示范客人 GuestDemo"};
        new AlertDialog.Builder(this).setTitle("装入应用到容器")
                .setItems(ops, (d, which) -> {
                    if (which == 0) {
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        i.setType("*/*");
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        startActivityForResult(i, 42);
                    } else if (which == 1) cloneDialog();
                    else background(() -> GuestApps.installGuestDemo(this));
                }).show();
    }

    private void cloneDialog() {
        // 勾选多选才引用克隆，未选不进容器（取消自动镜像全部）
        List<ApplicationInfo> user = GuestApps.cloneCandidates(this);
        String[] labels = new String[user.size()];
        boolean[] checked = new boolean[user.size()];
        java.util.Set<String> already = GuestApps.cloneRefs(this).keySet();
        for (int i = 0; i < user.size(); i++) {
            labels[i] = user.get(i).loadLabel(getPackageManager())
                    + "（" + user.get(i).packageName + "）"
                    + (already.contains(user.get(i).packageName) ? " · 已在容器" : "");
            checked[i] = already.contains(user.get(i).packageName);
        }
        new AlertDialog.Builder(this)
                .setTitle("勾选要克隆进容器的应用（引用真机包不复制，数据独立；未选不进）")
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("克隆所选", (d, w) -> {
                    java.util.List<ApplicationInfo> sel = new java.util.ArrayList<>();
                    for (int i = 0; i < user.size(); i++)
                        if (checked[i] && !already.contains(user.get(i).packageName))
                            sel.add(user.get(i));
                    if (sel.isEmpty()) { toast("未勾选新应用，未克隆任何 App"); return; }
                    background(() -> {
                        StringBuilder sb = new StringBuilder();
                        for (ApplicationInfo a : sel)
                            sb.append(GuestApps.installCloneRef(this, a)).append("\n");
                        return sb.toString().trim();
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void catalogDialog(String pkg) {
        File apk = GuestApps.apkFileFor(this, pkg);
        if (apk == null) { toast("无可静态读的 APK 路径（克隆引用宿主包，宿主已卸载则失效），无法解析动作目录"); return; }
        Catalog.Result r = Catalog.analyze(this, apk);
        StringBuilder sb = new StringBuilder(r.summary).append("\n\n页面（含未导出，点开直达）：\n");
        for (Catalog.Action a : r.actions) sb.append("· ").append(a.cls).append(a.exported ? " [导出]" : " [未导出]").append('\n');
        if (!r.receivers.isEmpty()) sb.append("\n广播接收器：\n").append(String.join("\n", r.receivers));
        if (!r.providers.isEmpty()) sb.append("\n\nProvider：\n").append(String.join("\n", r.providers));
        if (!r.permissions.isEmpty()) sb.append("\n\n声明权限：\n").append(String.join("\n", r.permissions));
        TextView tv = Ui.text(this, sb.toString(), 13, Ui.INK, false);
        tv.setPadding(Ui.dp(this, 18), Ui.dp(this, 12), Ui.dp(this, 18), Ui.dp(this, 12));
        tv.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this).setTitle("动作目录 · " + GuestApps.label(this, pkg))
                .setView(sv).setPositiveButton("关闭", null).show();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == 42 && res == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            background(() -> {
                try {
                    File out = new File(getCacheDir(), "install.apk");
                    try (InputStream in = getContentResolver().openInputStream(uri);
                         FileOutputStream fos = new FileOutputStream(out)) {
                        byte[] buf = new byte[65536]; int n;
                        while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                    }
                    return GuestApps.installApkFile(this, out);
                } catch (Exception e) { return "装入失败：" + e.getMessage(); }
            });
        }
    }

    interface Task { String run() throws Exception; }

    void background(Task task) {
        toast("处理中…");
        new Thread(() -> {
            String r;
            try { r = task.run(); } catch (Exception e) { r = "失败：" + e.getMessage(); }
            String msg = r;
            runOnUiThread(() -> { toast(msg); refresh(); });
        }).start();
    }

    private void confirm(String title, String msg, Runnable action) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(msg)
                .setPositiveButton("确认", (d, w) -> action.run())
                .setNegativeButton("取消", null).show();
    }

    private static final java.util.concurrent.ExecutorService SAVE_EXEC =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    private void saveLayout() {
        if (layout == null) return;
        // v0.4.10：写库移出主线程（单线程执行器保序），防回桌面 ANR
        final String items = String.join("\n", layout.items);
        final String dockStr = String.join("\n", layout.dock);
        SAVE_EXEC.execute(() -> {
            store.kvPut("desktop_layout", items);
            store.kvPut("desktop_dock", dockStr);
        });
    }

    private void toast(String s) {
        AppLog.log(s);
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private int batteryPct() {
        try {
            Intent i = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i != null) {
                int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0) return level * 100 / scale;
            }
        } catch (Exception ignored) {}
        return 100;
    }

    static String romName() {
        String m = (Build.MANUFACTURER + " " + Build.BRAND).toLowerCase();
        if (prop("ro.miui.ui.version.name") != null || m.contains("xiaomi") || m.contains("redmi")) return "HyperOS/MIUI";
        if (prop("ro.build.version.oplusrom") != null || m.contains("oppo") || m.contains("oneplus") || m.contains("realme")) return "ColorOS";
        if (prop("ro.vivo.os.version") != null || m.contains("vivo") || m.contains("iqoo")) return "OriginOS";
        if (m.contains("huawei") || m.contains("honor")) return "HarmonyOS";
        if (m.contains("samsung")) return "OneUI";
        return "原生 Android";
    }

    private float romCorner() {
        String rom = romName();
        if (rom.startsWith("Hyper")) return 16f;
        if (rom.startsWith("Color") || rom.startsWith("Origin")) return 18f;
        if (rom.startsWith("One")) return 20f;
        return 14f;
    }

    private static String prop(String key) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            String v = (String) c.getMethod("get", String.class).invoke(null, key);
            return v == null || v.isEmpty() ? null : v;
        } catch (Exception e) { return null; }
    }
}
