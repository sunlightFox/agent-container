package com.lucian.agentcontainer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.lucian.agentcontainer.agent.AgentLoop;
import com.lucian.agentcontainer.agent.GuestBridge;
import com.lucian.agentcontainer.agent.OpenAiModel;
import com.lucian.agentcontainer.harness.HarnessTools;
import com.lucian.agentcontainer.harness.KoogRunner;
import com.lucian.agentcontainer.harness.LocalCommands;
import com.lucian.agentcontainer.harness.Markdown;
import com.lucian.agentcontainer.harness.ModelProfiles;
import com.lucian.agentcontainer.harness.SessionLogic;
import com.lucian.agentcontainer.harness.Store;
import com.lucian.agentcontainer.remote.RemoteServer;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Agent 完整 App（Muse 简洁风）：多会话抽屉、浅色文本流、工具一步一行可展开、
 * 危险确认聊天内卡、追加排队、叫停、附件、目标 App/模型切换。
 * 内核 Koog 1.5.0；无 Key 时本地命令兜底并标注；Koog 任何失败（含 LinkageError）且未执行工具时回退 v0.3 循环/直连对话并标注。
 */
public class AgentActivity extends Activity {
    private Store store;
    private ModelProfiles profiles;
    private long sessionId;
    private String targetPkg = "";
    private long profileId;
    private LinearLayout messages;
    private ScrollView scroll;
    private TextView titleView, statusView, contextLine;
    private EditText input;
    private Button sendBtn;
    private FrameLayout drawer;
    private LinearLayout drawerList;
    private EditText drawerSearch;
    private final Queue<String> queue = new ConcurrentLinkedQueue<>();
    private volatile boolean running;
    private volatile HarnessTools.Env currentEnv;
    private String pendingAttachmentText = "";
    private String pendingAttachmentName = "";

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        AppLog.init(this);
        store = Store.get(this);
        profiles = new ModelProfiles(this);
        long fromIntent = getIntent().getLongExtra("session_id", 0);
        String targetFromIntent = getIntent().getStringExtra("target_pkg");
        if (fromIntent > 0 && store.session(fromIntent) != null) sessionId = fromIntent;
        else {
            String last = store.kv("last_session", "");
            sessionId = last.isEmpty() ? 0 : Long.parseLong(last);
            if (sessionId == 0 || store.session(sessionId) == null) sessionId = store.createSession("", 0);
        }
        loadSessionState();
        if (targetFromIntent != null && !targetFromIntent.isEmpty()) {
            targetPkg = targetFromIntent;
            store.updateSession(sessionId, null, null, targetPkg, null);
        }
        buildUi();
        renderHistory();
        updateHeader();
        // v0.4.5 远程控制宿主（服务默认关闭，只在菜单手动开启；本页销毁后远程执行返回 503）
        RemoteServer.get(this).setHost(remoteHost);
    }

    @Override protected void onDestroy() {
        RemoteServer.get(this).clearHost(remoteHost);
        super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        String pending = store.kv("pending_schedule_prompt", "");
        String pendingSession = store.kv("pending_schedule_session", "");
        if (!pending.isEmpty() && (pendingSession.isEmpty()
                || pendingSession.equals(String.valueOf(sessionId)) || pendingSession.equals("0"))) {
            store.kvPut("pending_schedule_prompt", "");
            store.kvPut("pending_schedule_session", "");
            submit(pending);
        }
    }

    private void loadSessionState() {
        SessionLogic.Session s = store.session(sessionId);
        if (s != null) { targetPkg = s.targetPkg; profileId = s.profileId; }
        if (profileId == 0) profileId = profiles.profile(0).id;
        store.kvPut("last_session", String.valueOf(sessionId));
    }

    // ---------------- UI ----------------
    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);
        LinearLayout col = Ui.col(this);

        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 6));
        top.addView(iconBtn("☰", v -> openDrawer()));
        LinearLayout titleCol = Ui.col(this);
        titleView = Ui.text(this, "新会话", 16, Ui.INK, true);
        titleView.setMaxLines(1);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statusView = Ui.text(this, "", 11, Ui.MUTED, false);
        titleCol.addView(titleView);
        titleCol.addView(statusView);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1);
        tp.leftMargin = Ui.dp(this, 6);
        top.addView(titleCol, tp);
        top.addView(iconBtn("✎", v -> newSession()));
        top.addView(iconBtn("···", v -> mainMenu()));
        col.addView(top, Ui.lpw(this, 0));
        col.addView(divider());

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        messages = Ui.col(this);
        messages.setPadding(Ui.dp(this, 18), Ui.dp(this, 14), Ui.dp(this, 18), Ui.dp(this, 14));
        scroll.addView(messages, new ScrollView.LayoutParams(-1, -2));
        col.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        contextLine = Ui.text(this, "", 11, Ui.FAINT, false);
        contextLine.setPadding(Ui.dp(this, 20), 0, Ui.dp(this, 20), Ui.dp(this, 4));
        col.addView(contextLine, Ui.lpw(this, 0));

        LinearLayout inputBar = Ui.row(this);
        inputBar.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 12));
        inputBar.addView(iconBtn("＋", v -> plusMenu()));
        input = new EditText(this);
        input.setHint("让 Agent 做点什么…");
        input.setTextSize(15);
        input.setTextColor(Ui.INK);
        input.setHintTextColor(Ui.FAINT);
        input.setBackground(Ui.roundStroke(Ui.SURFACE, Ui.LINE, 22, this));
        input.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 10));
        input.setMaxLines(4);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(0, -2, 1);
        ip.leftMargin = Ui.dp(this, 4);
        ip.rightMargin = Ui.dp(this, 4);
        inputBar.addView(input, ip);
        inputBar.addView(iconBtn("🎙", v -> voiceInput()));
        sendBtn = new Button(this);
        sendBtn.setText("↑");
        sendBtn.setTextSize(18);
        sendBtn.setTextColor(Color.WHITE);
        sendBtn.setBackground(Ui.round(Ui.ACCENT, 22, this));
        sendBtn.setMinWidth(Ui.dp(this, 44));
        sendBtn.setMinHeight(Ui.dp(this, 44));
        sendBtn.setOnClickListener(v -> {
            if (running) stopCurrent();
            else {
                String text = input.getText().toString().trim();
                if (!text.isEmpty()) { input.setText(""); submit(text); }
            }
        });
        inputBar.addView(sendBtn, new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44)));
        col.addView(inputBar, Ui.lpw(this, 0));
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));

        drawer = buildDrawer();
        drawer.setVisibility(View.GONE);
        root.addView(drawer, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(Ui.LINE);
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, Ui.dp(this, 1)));
        return v;
    }

    private Button iconBtn(String s, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(17);
        b.setTextColor(Ui.INK);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinWidth(Ui.dp(this, 42));
        b.setMinHeight(Ui.dp(this, 42));
        b.setOnClickListener(click);
        return b;
    }

    private FrameLayout buildDrawer() {
        FrameLayout wrap = new FrameLayout(this);
        View scrim = new View(this);
        scrim.setBackgroundColor(Color.argb(90, 0, 0, 0));
        scrim.setOnClickListener(v -> drawer.setVisibility(View.GONE));
        wrap.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout panel = Ui.col(this);
        panel.setBackgroundColor(Color.WHITE);
        panel.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16));
        LinearLayout head = Ui.row(this);
        head.addView(Ui.text(this, "会话", 18, Ui.INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        Button add = Ui.pill(this, "＋ 新建", true);
        add.setOnClickListener(v -> { drawer.setVisibility(View.GONE); newSession(); });
        head.addView(add);
        panel.addView(head, Ui.lpw(this, 0));
        drawerSearch = Ui.input(this, "搜索会话", "");
        drawerSearch.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) { renderDrawer(); }
            public void afterTextChanged(android.text.Editable s) {}
        });
        panel.addView(drawerSearch, Ui.lpw(this, 12));
        ScrollView sv = new ScrollView(this);
        drawerList = Ui.col(this);
        sv.addView(drawerList, new ScrollView.LayoutParams(-1, -2));
        panel.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(Ui.dp(this, 300), -1);
        pp.gravity = Gravity.START;
        wrap.addView(panel, pp);
        return wrap;
    }

    private void openDrawer() {
        renderDrawer();
        drawer.setVisibility(View.VISIBLE);
    }

    private void renderDrawer() {
        drawerList.removeAllViews();
        List<SessionLogic.Session> all = SessionLogic.search(store.sessions(),
                drawerSearch.getText().toString());
        boolean pinnedHead = false, recentHead = false;
        for (SessionLogic.Session s : all) {
            if (s.pinned && !pinnedHead) { drawerList.addView(sectionLabel("置顶")); pinnedHead = true; }
            if (!s.pinned && !recentHead) { drawerList.addView(sectionLabel("最近")); recentHead = true; }
            LinearLayout item = Ui.col(this);
            item.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
            if (s.id == sessionId) item.setBackground(Ui.round(Ui.SURFACE, 12, this));
            TextView t = Ui.text(this, (s.pinned ? "📌 " : "") + s.title, 15, Ui.INK, s.id == sessionId);
            t.setMaxLines(1);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            item.addView(t);
            String sub = Ui.timeAgo(s.updatedAt)
                    + (s.targetPkg.isEmpty() ? "" : " · " + GuestApps.label(this, s.targetPkg))
                    + (s.preview.isEmpty() ? "" : " · " + s.preview);
            TextView st = Ui.text(this, sub, 12, Ui.MUTED, false);
            st.setMaxLines(1);
            st.setEllipsize(android.text.TextUtils.TruncateAt.END);
            item.addView(st, Ui.lpw(this, 2));
            item.setOnClickListener(v -> {
                drawer.setVisibility(View.GONE);
                switchSession(s.id);
            });
            item.setOnLongClickListener(v -> { sessionMenu(s); return true; });
            drawerList.addView(item, Ui.lpw(this, 2));
        }
        if (all.isEmpty()) drawerList.addView(Ui.text(this, "没有匹配的会话", 14, Ui.MUTED, false));
    }

    private TextView sectionLabel(String s) {
        TextView t = Ui.text(this, s, 12, Ui.FAINT, true);
        t.setPadding(Ui.dp(this, 12), Ui.dp(this, 14), 0, Ui.dp(this, 4));
        return t;
    }

    private void sessionMenu(SessionLogic.Session s) {
        String[] ops = {s.pinned ? "取消置顶" : "置顶", "重命名", "删除会话"};
        new AlertDialog.Builder(this).setTitle(s.title).setItems(ops, (d, which) -> {
            if (which == 0) {
                store.updateSession(s.id, null, !s.pinned, null, null);
                renderDrawer();
            } else if (which == 1) {
                EditText name = Ui.input(this, "会话名称", s.title);
                new AlertDialog.Builder(this).setTitle("重命名").setView(name)
                        .setPositiveButton("保存", (dd, w) -> {
                            store.updateSession(s.id, name.getText().toString().trim(), null, null, null);
                            renderDrawer(); updateHeader();
                        }).setNegativeButton("取消", null).show();
            } else {
                new AlertDialog.Builder(this).setTitle("删除会话")
                        .setMessage("删除「" + s.title + "」及其消息？不可恢复。")
                        .setPositiveButton("删除", (dd, w) -> {
                            store.deleteSession(s.id);
                            if (s.id == sessionId) {
                                List<SessionLogic.Session> rest = store.sessions();
                                sessionId = rest.isEmpty() ? store.createSession("", 0) : rest.get(0).id;
                                loadSessionState(); renderHistory(); updateHeader();
                            }
                            renderDrawer();
                        }).setNegativeButton("取消", null).show();
            }
        }).show();
    }

    private void newSession() {
        sessionId = store.createSession("", 0);
        targetPkg = "";
        profileId = profiles.profile(0).id;
        store.updateSession(sessionId, null, null, "", profileId);
        loadSessionState();
        renderHistory();
        updateHeader();
        input.requestFocus();
    }

    private void switchSession(long id) {
        if (running) { toast("当前任务执行中，先停止再切换会话"); return; }
        sessionId = id;
        loadSessionState();
        renderHistory();
        updateHeader();
    }

    private void updateHeader() {
        SessionLogic.Session s = store.session(sessionId);
        titleView.setText(s == null ? "新会话" : s.title);
        ModelProfiles.Profile p = profiles.profile(profileId);
        statusView.setText((running ? "执行中 · " : "") + p.name + " · " + p.model
                + (profiles.apiKey(p).isEmpty() ? " · 未配 Key（本地命令）" : ""));
        contextLine.setText((targetPkg.isEmpty() ? "未选目标 App（＋里选）"
                : "目标：" + GuestApps.label(this, targetPkg))
                + (pendingAttachmentName.isEmpty() ? "" : " · 附件：" + pendingAttachmentName));
    }

    // ---------------- 消息渲染 ----------------
    private void renderHistory() {
        messages.removeAllViews();
        List<Object[]> merged = new ArrayList<>();
        for (Store.Msg m : store.messages(sessionId))
            merged.add(new Object[]{m.at, new String[]{m.role, m.content, String.valueOf(m.at)}});
        for (String[] tc : store.toolCalls(sessionId)) merged.add(new Object[]{Long.parseLong(tc[4]), tc});
        merged.sort((a, b) -> Long.compare((Long) a[0], (Long) b[0]));
        if (merged.isEmpty()) {
            addSystem("我是容器里的 Agent。装入 App 后让我操作它，也可以直接聊、写文件、查资料、记记忆。");
            addAssistant("试试：\n- 打开记账 App 记一笔 35 元午餐\n- 把这周的工作整理成周报存到工作区\n- /帮助 查看无模型时的本地命令");
        }
        for (Object[] e : merged) {
            String[] row = (String[]) e[1];
            if (row.length == 3) {
                if (row[0].equals("user")) addUser(row[1]);
                else if (row[0].equals("system")) addSystem(row[1]);
                else addAssistant(row[1]);
            } else {
                addToolRow(row[0], row[1], row[2], row[3].equals("ok"));
            }
        }
        scrollToBottom();
    }

    private void addUser(String text) {
        TextView t = Ui.text(this, text, 15, Ui.INK, false);
        t.setBackground(Ui.round(Ui.SURFACE, 16, this));
        t.setPadding(Ui.dp(this, 14), Ui.dp(this, 9), Ui.dp(this, 14), Ui.dp(this, 9));
        LinearLayout wrap = Ui.row(this);
        wrap.setGravity(Gravity.END);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.leftMargin = Ui.dp(this, 48);
        wrap.addView(t, p);
        messages.addView(wrap, Ui.lpw(this, 10));
        scrollToBottom();
    }

    private void addSystem(String text) {
        TextView t = Ui.text(this, text, 11, Ui.FAINT, false);
        t.setGravity(Gravity.CENTER);
        messages.addView(t, Ui.lpw(this, 10));
        scrollToBottom();
    }

    private void addAssistant(String markdown) {
        LinearLayout box = Ui.col(this);
        for (Markdown.Block b : Markdown.parse(markdown)) box.addView(renderBlock(b));
        messages.addView(box, Ui.lpw(this, 10));
        scrollToBottom();
    }

    private View renderBlock(Markdown.Block b) {
        switch (b.type) {
            case "h1": return Ui.text(this, Markdown.stripInline(b.text), 20, Ui.INK, true);
            case "h2": return Ui.text(this, Markdown.stripInline(b.text), 17, Ui.INK, true);
            case "h3": return Ui.text(this, Markdown.stripInline(b.text), 15, Ui.INK, true);
            case "li": {
                TextView t = Ui.text(this, "·  " + Markdown.stripInline(b.text), 15, Ui.INK, false);
                t.setPadding(Ui.dp(this, 8), Ui.dp(this, 2), 0, Ui.dp(this, 2));
                return t;
            }
            case "quote": {
                TextView t = Ui.text(this, Markdown.stripInline(b.text), 14, Ui.MUTED, false);
                t.setPadding(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
                t.setBackground(Ui.round(Ui.SURFACE, 8, this));
                return t;
            }
            case "code": {
                LinearLayout box = Ui.col(this);
                box.setBackground(Ui.round(Color.rgb(24, 24, 28), 12, this));
                box.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));
                if (!b.lang.isEmpty()) box.addView(Ui.text(this, b.lang, 11, Ui.FAINT, false));
                TextView code = Ui.text(this, b.text, 13, Color.rgb(235, 235, 240), false);
                code.setTypeface(android.graphics.Typeface.MONOSPACE);
                code.setTextIsSelectable(true);
                box.addView(code, Ui.lpw(this, 2));
                Button copy = Ui.pill(this, "复制", false);
                copy.setOnClickListener(v -> {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager)
                            getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("code", b.text));
                    toast("已复制");
                });
                box.addView(copy, Ui.lpw(this, 6));
                return box;
            }
            case "table": {
                LinearLayout box = Ui.col(this);
                box.setBackground(Ui.roundStroke(Color.WHITE, Ui.LINE, 10, this));
                box.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
                for (String row : b.text.split("\n")) {
                    LinearLayout r = Ui.row(this);
                    for (String cellText : Markdown.tableCells(row)) {
                        TextView c = Ui.text(this, Markdown.stripInline(cellText), 13, Ui.INK, false);
                        c.setPadding(Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 4));
                        r.addView(c, new LinearLayout.LayoutParams(0, -2, 1));
                    }
                    box.addView(r);
                }
                return box;
            }
            default: {
                TextView t = Ui.text(this, Markdown.stripInline(b.text), 15, Ui.INK, false);
                t.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 2));
                t.setTextIsSelectable(true);
                return t;
            }
        }
    }

    /** 工具一步一行，可展开看参数与结果。返回行容器供执行中更新状态。 */
    private LinearLayout addToolRow(String tool, String args, String result, boolean ok) {
        LinearLayout box = Ui.col(this);
        TextView head = Ui.text(this, (ok ? "✓ " : "✗ ") + toolLabel(tool)
                + (args == null || args.isEmpty() ? "" : " · " + clip(args, 40)), 13, Ui.MUTED, false);
        head.setPadding(Ui.dp(this, 10), Ui.dp(this, 5), Ui.dp(this, 10), Ui.dp(this, 5));
        box.setBackground(Ui.round(Ui.SURFACE, 10, this));
        TextView detail = Ui.text(this, clip(result == null ? "" : result, 3000), 12, Ui.MUTED, false);
        detail.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), Ui.dp(this, 8));
        detail.setVisibility(View.GONE);
        detail.setTextIsSelectable(true);
        head.setOnClickListener(v -> detail.setVisibility(
                detail.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        box.addView(head);
        box.addView(detail);
        box.setTag(new Object[]{head, detail});
        messages.addView(box, Ui.lpw(this, 6));
        scrollToBottom();
        return box;
    }

    private String toolLabel(String tool) {
        switch (tool) {
            case "guest_snapshot": return "读控件树";
            case "guest_action": return "操作 App";
            case "guest_open_app": return "打开 App";
            case "guest_list_apps": return "列容器 App";
            case "guest_catalog": return "看动作目录";
            case "guest_data_dir": return "看客人数据目录";
            case "guest_grant_all_permissions": return "授予虚拟权限";
            case "file_list": return "列工作区";
            case "file_read": return "读文件";
            case "file_write": return "写文件";
            case "file_delete": return "删文件";
            case "web_search": return "联网搜索";
            case "web_fetch": return "抓网页";
            case "script_run": return "跑受限脚本";
            case "memory_remember": return "记记忆";
            case "memory_list": return "读记忆";
            case "memory_forget": return "删记忆";
            case "todo_add": case "todo_list": case "todo_done": return "任务清单";
            case "schedule_create": case "schedule_list": return "定时任务";
            case "mcp_list_tools": case "mcp_call": return "MCP 工具";
            default: return tool;
        }
    }

    private void scrollToBottom() {
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    // ---------------- 菜单 ----------------
    private void mainMenu() {
        String[] ops = {"装入应用", "目标 App", "切换模型", "模型与搜索设置", "技能 · 记忆 · 定时 · 文件",
                "远程控制" + (RemoteServer.get(this).isRunning() ? "（已开启 " + RemoteServer.get(this).bindAddress() + "）" : ""),
                "权限与能力清单", "运行日志", "回桌面"};
        new AlertDialog.Builder(this).setTitle("Agent").setItems(ops, (d, which) -> {
            switch (which) {
                case 0: installDialog(); break;
                case 1: targetDialog(); break;
                case 2: modelDialog(); break;
                case 3: startActivity(new Intent(this, ManageActivity.class).putExtra("page", "models")); break;
                case 4: startActivity(new Intent(this, ManageActivity.class).putExtra("page", "harness")); break;
                case 5: remoteDialog(); break;
                case 6: startActivity(new Intent(this, ManageActivity.class).putExtra("page", "caps")); break;
                case 7: startActivity(new Intent(this, ManageActivity.class).putExtra("page", "logs")); break;
                case 8: finish(); break;
            }
        }).show();
    }

    // ---------------- 远程控制（v0.4.5） ----------------
    /** 远程宿主：命令走 LocalCommands、guest 走 HarnessTools.executeGuestAction 同路径；
     *  危险确认复用 confirmDangerTimed（60s 超时拒绝）。在远程客户端线程上调用。 */
    private final RemoteServer.Host remoteHost = new RemoteServer.Host() {
        @Override public String executeCommand(String text) {
            HarnessTools.Env env = new HarnessTools.Env(AgentActivity.this, sessionId, targetPkg,
                    (title, detail) -> confirmDangerTimed(title, detail,
                            RemoteServer.CONFIRM_TIMEOUT_MS) == 1,
                    null);
            String result = LocalCommands.execute(env, text);
            syncRemoteTarget(env.targetPkg);
            return result;
        }

        @Override public String executeGuest(String pkg, String actionJson) {
            final int[] confirmCode = {1};
            HarnessTools.Env env = new HarnessTools.Env(AgentActivity.this, sessionId, pkg,
                    (title, detail) -> {
                        confirmCode[0] = confirmDangerTimed(title, detail,
                                RemoteServer.CONFIRM_TIMEOUT_MS);
                        return confirmCode[0] == 1;
                    },
                    null);
            try {
                String result = HarnessTools.executeGuestAction(env, pkg, actionJson);
                syncRemoteTarget(env.targetPkg);
                if (confirmCode[0] == -1 && result.startsWith("用户拒绝"))
                    return "远程危险动作确认超时（60s）或手机端无确认界面，未执行：" + actionJson;
                return result;
            } catch (Exception e) {
                return "失败：" + e.getMessage();
            }
        }

        @Override public int confirmDanger(String title, String detail, long timeoutMs) {
            return confirmDangerTimed(title, detail, timeoutMs);
        }
    };

    private void syncRemoteTarget(String pkg) {
        if (pkg != null && !pkg.isEmpty() && !pkg.equals(targetPkg)) {
            targetPkg = pkg;
            store.updateSession(sessionId, null, null, targetPkg, null);
            runOnUiThread(this::updateHeader);
        }
    }

    private void remoteDialog() {
        RemoteServer server = RemoteServer.get(this);
        if (server.isRunning()) {
            new AlertDialog.Builder(this)
                    .setTitle("远程控制")
                    .setMessage(server.statusText()
                            + "\n\n端点：GET /health、POST /command、POST /guest"
                            + "（请求头 X-Pair-Token）。操作记录在「运行日志」搜 [Remote]。"
                            + "\n危险动作会在本机弹确认，60s 未确认自动拒绝。")
                    .setPositiveButton("关闭远程控制", (d, w) -> {
                        server.stop();
                        toast("远程控制已关闭");
                    })
                    .setNeutralButton("重置令牌", (d, w) -> {
                        String token = server.resetToken();
                        if (token != null) showTokenDialog(server.bindAddress(), token, "令牌已重置，旧令牌立即失效。");
                    })
                    .setNegativeButton("撤销令牌并关闭", (d, w) -> {
                        server.revoke();
                        toast("配对令牌已撤销，远程控制已关闭");
                    })
                    .show();
        } else {
            AlertDialog.Builder b = new AlertDialog.Builder(this)
                    .setTitle("远程控制")
                    .setMessage(server.statusText()
                            + "\n\n开启后只绑私有网地址（优先 Tailscale 100.64.0.0/10，"
                            + "其次局域网私有地址），端口 8765，绝不绑公网；无私有地址拒绝开启。"
                            + "\n开启时生成随机配对令牌，只显示一次（本机只存哈希）；"
                            + "远程请求须带 X-Pair-Token，危险动作在本机弹确认。"
                            + "\n明文 HTTP 只应在 Tailscale 私有网内使用。开启期间请保持 Agent 页打开。")
                    .setPositiveButton("开启远程控制", (d, w) -> new Thread(() -> {
                        RemoteServer.StartResult r = server.start();
                        runOnUiThread(() -> {
                            if (r.ok) showTokenDialog(r.bind, r.token, r.message);
                            else new AlertDialog.Builder(this).setTitle("远程控制未开启")
                                    .setMessage(r.message).setPositiveButton("知道了", null).show();
                        });
                    }).start())
                    .setNegativeButton("取消", null);
            if (server.hasToken()) b.setNeutralButton("撤销已存令牌", (d, w) -> {
                server.revoke();
                toast("已撤销已存配对令牌");
            });
            b.show();
        }
    }

    /** 配对令牌只显示一次：关掉后本机只剩哈希，忘了只能重置重新配对。 */
    private void showTokenDialog(String bind, String token, String note) {
        new AlertDialog.Builder(this)
                .setTitle("配对令牌（只显示一次）")
                .setMessage(note + "\n\n绑定地址：" + bind
                        + "\n配对令牌：" + token
                        + "\n\n在 Tailscale 私有网内用请求头 X-Pair-Token: <令牌> 访问。"
                        + "令牌不要发到公网/聊天记录；关掉此对话框后不再显示，忘了在菜单「远程控制」重置。")
                .setPositiveButton("复制令牌", (d, w) -> {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager)
                            getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(
                            android.content.ClipData.newPlainText("pair-token", token));
                    toast("令牌已复制（粘贴配对后请清除剪贴板）");
                })
                .setNegativeButton("已记录，关闭", null)
                .show();
    }

    private void plusMenu() {
        String[] ops = {"添加附件（图片/文件）", "装入应用", "选择目标 App", "切换模型"};
        new AlertDialog.Builder(this).setTitle("添加").setItems(ops, (d, which) -> {
            if (which == 0) pickAttachment();
            else if (which == 1) installDialog();
            else if (which == 2) targetDialog();
            else modelDialog();
        }).show();
    }

    private void targetDialog() {
        List<String> pkgs = GuestApps.knownPackages(this);
        String[] labels = new String[pkgs.size() + 1];
        labels[0] = "不选目标（通用任务）";
        for (int i = 0; i < pkgs.size(); i++)
            labels[i + 1] = GuestApps.label(this, pkgs.get(i)) + "（" + pkgs.get(i) + "）";
        new AlertDialog.Builder(this).setTitle("目标 App（本会话）").setItems(labels, (d, which) -> {
            targetPkg = which == 0 ? "" : pkgs.get(which - 1);
            store.updateSession(sessionId, null, null, targetPkg, null);
            updateHeader();
        }).show();
    }

    private void modelDialog() {
        List<ModelProfiles.Profile> ps = profiles.profiles();
        String[] labels = new String[ps.size()];
        for (int i = 0; i < ps.size(); i++)
            labels[i] = ps.get(i).name + " · " + ps.get(i).model + (profiles.apiKey(ps.get(i)).isEmpty() ? "（未配 Key）" : "");
        new AlertDialog.Builder(this).setTitle("切换模型（本会话）").setItems(labels, (d, which) -> {
            profileId = ps.get(which).id;
            store.updateSession(sessionId, null, null, null, profileId);
            updateHeader();
        }).show();
    }

    private void installDialog() {
        String[] ops = {"从文件选择 APK 装入", "克隆手机已装应用", "装入示范客人 GuestDemo"};
        new AlertDialog.Builder(this).setTitle("装入应用到容器").setItems(ops, (d, which) -> {
            if (which == 0) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.setType("*/*");
                i.addCategory(Intent.CATEGORY_OPENABLE);
                startActivityForResult(i, 42);
            } else if (which == 1) {
                List<android.content.pm.ApplicationInfo> user = GuestApps.cloneCandidates(this);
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
                        .setTitle("勾选克隆（引用真机包不复制，未选不进）")
                        .setMultiChoiceItems(labels, checked,
                                (dd, idx, isChecked) -> checked[idx] = isChecked)
                        .setPositiveButton("克隆所选", (dd, w) -> {
                            java.util.List<android.content.pm.ApplicationInfo> sel =
                                    new java.util.ArrayList<>();
                            for (int i = 0; i < user.size(); i++)
                                if (checked[i] && !already.contains(user.get(i).packageName))
                                    sel.add(user.get(i));
                            if (sel.isEmpty()) { toast("未勾选新应用，未克隆任何 App"); return; }
                            background(() -> {
                                StringBuilder sb = new StringBuilder();
                                for (android.content.pm.ApplicationInfo a : sel)
                                    sb.append(GuestApps.installCloneRef(this, a)).append("\n");
                                return sb.toString().trim();
                            });
                        })
                        .setNegativeButton("取消", null)
                        .show();
            } else background(() -> GuestApps.installGuestDemo(this));
        }).show();
    }

    private void pickAttachment() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("*/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(i, 43);
    }

    private void voiceInput() {
        try {
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN");
            startActivityForResult(i, 44);
        } catch (Exception e) {
            toast("本机无可用语音识别服务");
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        if (req == 44) {
            ArrayList<String> results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (results != null && !results.isEmpty()) input.setText(results.get(0));
            return;
        }
        Uri uri = data.getData();
        if (uri == null) return;
        if (req == 42) {
            background(() -> {
                File out = new File(getCacheDir(), "install.apk");
                copyUri(uri, out);
                return GuestApps.installApkFile(this, out);
            });
        } else if (req == 43) {
            new Thread(() -> {
                try {
                    String name = queryName(uri);
                    File dir = new File(getFilesDir(), "workspace/attachments");
                    dir.mkdirs();
                    File out = new File(dir, name);
                    copyUri(uri, out);
                    String text;
                    if (isTextFile(name)) {
                        byte[] bytes = java.nio.file.Files.readAllBytes(out.toPath());
                        text = new String(bytes, 0, Math.min(bytes.length, 20000),
                                java.nio.charset.StandardCharsets.UTF_8);
                    } else if (isImage(name)) {
                        text = "（图片附件 " + name + " 已存入工作区 attachments/；图片理解取决于所配模型是否支持多模态）";
                    } else {
                        text = "（附件 " + name + " 已存入工作区 attachments/，可用 file_read 读文本类文件）";
                    }
                    runOnUiThread(() -> {
                        pendingAttachmentName = name;
                        pendingAttachmentText = text;
                        updateHeader();
                        toast("附件已添加：" + name);
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> toast("附件添加失败：" + e.getMessage()));
                }
            }).start();
        }
    }

    private void copyUri(Uri uri, File out) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri);
             FileOutputStream fos = new FileOutputStream(out)) {
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
        }
    }

    private String queryName(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Exception ignored) {}
        return "attachment-" + System.currentTimeMillis();
    }

    private boolean isTextFile(String name) {
        String n = name.toLowerCase();
        return n.endsWith(".txt") || n.endsWith(".md") || n.endsWith(".json") || n.endsWith(".csv")
                || n.endsWith(".log") || n.endsWith(".xml") || n.endsWith(".java") || n.endsWith(".py");
    }

    private boolean isImage(String name) {
        String n = name.toLowerCase();
        return n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".webp");
    }

    interface Task { String run() throws Exception; }

    private void background(Task task) {
        toast("处理中…");
        new Thread(() -> {
            String r;
            try { r = task.run(); } catch (Exception e) { r = "失败：" + e.getMessage(); }
            String msg = r;
            runOnUiThread(() -> toast(msg));
        }).start();
    }

    // ---------------- 执行 ----------------
    private void submit(String text) {
        String full = pendingAttachmentText.isEmpty() ? text
                : text + "\n\n[附件 " + pendingAttachmentName + "]\n" + pendingAttachmentText;
        pendingAttachmentText = "";
        pendingAttachmentName = "";
        store.addMessage(sessionId, "user", text);
        SessionLogic.Session s = store.session(sessionId);
        if (s != null && (s.title.equals("新会话") || s.title.isEmpty()))
            store.updateSession(sessionId, SessionLogic.titleFrom(text), null, null, null);
        addUser(text);
        updateHeader();
        if (running) {
            queue.add(full);
            addSystem("已排队，当前任务完成后自动执行");
            return;
        }
        runTask(full);
    }

    private void runTask(String text) {
        running = true;
        sendBtn.setText("■");
        updateHeader();
        final long runSession = sessionId;
        final String runTarget = targetPkg;
        final ModelProfiles.Profile profile = profiles.profile(profileId);
        final List<String> history = new ArrayList<>();
        for (Store.Msg m : store.messages(runSession))
            if (!m.role.equals("system")) history.add(m.role + ": " + m.content);
        if (!history.isEmpty()) history.remove(history.size() - 1);

        HarnessTools.Env env = new HarnessTools.Env(this, runSession, runTarget,
                this::confirmDanger,
                new HarnessTools.StepListener() {
                    private LinearLayout currentRow;
                    public void onStart(String tool, String args) {
                        runOnUiThread(() -> currentRow = addToolRow(tool, args, "执行中…", true));
                    }
                    public void onEnd(String tool, String result, boolean ok) {
                        runOnUiThread(() -> {
                            if (currentRow != null) {
                                Object[] tag = (Object[]) currentRow.getTag();
                                TextView head = (TextView) tag[0];
                                TextView detail = (TextView) tag[1];
                                head.setText((ok ? "✓ " : "✗ ") + toolLabel(tool));
                                detail.setText(clip(result, 3000));
                            }
                        });
                    }
                });
        currentEnv = env;

        new Thread(() -> {
            String reply;
            if (profiles.apiKey(profile).isEmpty() || LocalCommands.isCommand(text)) {
                reply = LocalCommands.isCommand(text)
                        ? LocalCommands.execute(env, text)
                        : "还没配模型 Key（接口地址与模型已预设），先用本地命令（/帮助 查看），或在菜单「模型与搜索设置」里填 Key 后测试连接。\n\n"
                                + LocalCommands.help();
                finishTask(runSession, reply, env);
                return;
            }
            final String[] result = new String[2];
            CountDownLatch latch = new CountDownLatch(1);
            try {
                KoogRunner.run(this, env, profile, text, history, new KoogRunner.Listener() {
                    public void onEvent(String eventText) {
                        AppLog.log("[Koog] " + eventText);
                    }
                    public void onDone(String finalText, String error) {
                        result[0] = finalText;
                        result[1] = error;
                        latch.countDown();
                    }
                });
            } catch (Throwable t) {
                // 含 NoClassDefFoundError 等 LinkageError：类加载期失败也不能让聊天直接挂
                AppLog.log("Koog 入口失败：" + t);
                result[1] = t.getMessage() == null ? t.toString() : t.getMessage();
                latch.countDown();
            }
            try { latch.await(); } catch (InterruptedException ignored) {}
            if (env.stopped) {
                finishTask(runSession, "已停止。已执行的工具步骤见上方记录。", env);
            } else if (result[1] == null) {
                finishTask(runSession, result[0] == null || result[0].trim().isEmpty()
                        ? "（模型没有返回文本，工具结果见上方步骤）" : result[0], env);
            } else {
                // 任何 Throwable（含 Error）都兜底：未执行工具才重跑，防重复执行
                String mode = SessionLogic.fallbackMode(
                        !runTarget.isEmpty(), env.toolExecutions.get());
                if (mode.equals("guest")) {
                    String fallback = runFallbackLoop(env, profile, text, runTarget);
                    finishTask(runSession, "Koog 调用失败（" + clip(result[1], 160)
                            + "），已回退 v0.3 规划循环：\n\n" + fallback, env);
                } else if (mode.equals("chat")) {
                    try {
                        String chatReply = new OpenAiModel(profile.baseUrl,
                                profiles.apiKey(profile), profile.model)
                                .chat(null, history, text);
                        finishTask(runSession, "（Koog 调用失败：" + clip(result[1], 120)
                                + "，已回退直连模型对话）\n\n" + chatReply, env);
                    } catch (Throwable t2) {
                        finishTask(runSession, "执行失败：" + result[1]
                                + "\n回退直连也失败：" + t2.getMessage()
                                + "\n\n检查模型设置（地址/Key/模型名/网络）后重试。", env);
                    }
                } else {
                    finishTask(runSession, "执行中途失败：" + result[1]
                            + "\n\n已执行的工具步骤见上方（为防重复执行不自动重跑）；"
                            + "检查模型设置后可重新下指令。", env);
                }
            }
        }).start();
    }

    private String runFallbackLoop(HarnessTools.Env env, ModelProfiles.Profile profile,
                                   String text, String target) {
        StringBuilder log = new StringBuilder();
        GuestBridge bridge = new GuestBridge(this, target);
        AgentLoop loop = new AgentLoop(
                new OpenAiModel(profile.baseUrl, profiles.apiKey(profile), profile.model),
                bridge,
                (a, targetText) -> confirmDanger("危险动作确认", a.describe()
                        + (targetText == null || targetText.isEmpty() ? "" : "\n目标控件：" + targetText)),
                line -> log.append(line).append('\n'),
                new AgentLoop.Config());
        AgentLoop.Outcome r = loop.run(text, target, bridge.catalogText(GuestApps.apkFileFor(this, target)));
        return "结果：" + r + "\n\n" + log;
    }

    private void finishTask(long runSession, String reply, HarnessTools.Env env) {
        store.addMessage(runSession, "assistant", reply);
        runOnUiThread(() -> {
            if (runSession == sessionId) revealAssistant(reply);
            running = false;
            currentEnv = null;
            sendBtn.setText("↑");
            updateHeader();
            String next = queue.poll();
            if (next != null) runTask(next);
        });
    }

    /** 最终文本渐进显示（工具步骤实时；模型整段返回后逐段呈现）。 */
    private void revealAssistant(String reply) {
        if (reply.length() <= 240) { addAssistant(reply); return; }
        LinearLayout box = Ui.col(this);
        TextView t = Ui.text(this, "", 15, Ui.INK, false);
        box.addView(t);
        messages.addView(box, Ui.lpw(this, 10));
        final int[] pos = {0};
        android.os.Handler handler = new android.os.Handler(getMainLooper());
        Runnable step = new Runnable() {
            public void run() {
                pos[0] = Math.min(reply.length(), pos[0] + 120);
                t.setText(Markdown.stripInline(reply.substring(0, pos[0])));
                scrollToBottom();
                if (pos[0] < reply.length()) handler.postDelayed(this, 30);
                else {
                    messages.removeView(box);
                    addAssistant(reply);
                }
            }
        };
        handler.post(step);
    }

    private boolean confirmDanger(String title, String detail) {
        return confirmDangerTimed(title, detail, 0) == 1;
    }

    /**
     * 危险确认对话框（手机端）：1=确认，0=拒绝/取消，-1=超时（timeoutMs>0 时，
     * 超时自动关对话框按拒绝处理）。远程危险动作复用此机制，超时 60s。
     */
    private int confirmDangerTimed(String title, String detail, long timeoutMs) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean answer = new AtomicBoolean(false);
        final AlertDialog[] dialogRef = new AlertDialog[1];
        runOnUiThread(() -> {
            AlertDialog d = new AlertDialog.Builder(this)
                    .setTitle("⚠ " + title)
                    .setMessage(detail)
                    .setPositiveButton("确认执行", (dd, w) -> { answer.set(true); latch.countDown(); })
                    .setNegativeButton("取消（不修改）", (dd, w) -> latch.countDown())
                    .setOnCancelListener(dd -> latch.countDown())
                    .create();
            dialogRef[0] = d;
            d.show();
        });
        boolean inTime;
        try {
            inTime = timeoutMs > 0
                    ? latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                    : awaitForever(latch);
        } catch (InterruptedException e) {
            inTime = false;
        }
        if (!inTime) {
            runOnUiThread(() -> { if (dialogRef[0] != null) dialogRef[0].dismiss(); });
            return -1;
        }
        return answer.get() ? 1 : 0;
    }

    private static boolean awaitForever(CountDownLatch latch) throws InterruptedException {
        latch.await();
        return true;
    }

    private void stopCurrent() {
        if (currentEnv != null) currentEnv.stopped = true;
        queue.clear();
        addSystem("正在停止…（当前工具步完成后停下）");
        toast("已请求停止");
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    private void toast(String s) {
        AppLog.log(s);
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}
