package com.lucian.agentcontainer;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import com.lucian.agentcontainer.agent.OpenAiModel;
import com.lucian.agentcontainer.harness.ModelDefaults;
import com.lucian.agentcontainer.harness.ModelProfiles;
import com.lucian.agentcontainer.harness.Scheduler;
import com.lucian.agentcontainer.harness.Store;
import com.lucian.agentcontainer.harness.Workspace;
import java.io.File;
import java.util.List;

/** 设置与管理：模型 profiles/搜索/MCP、技能/记忆/定时/文件、权限与能力清单、日志。 */
public class ManageActivity extends Activity {
    private Store store;
    private ModelProfiles profiles;
    private LinearLayout content;
    private String page = "models";

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        AppLog.init(this);
        store = Store.get(this);
        profiles = new ModelProfiles(this);
        page = getIntent().getStringExtra("page");
        if (page == null) page = "models";
        buildUi();
        render();
    }

    private void buildUi() {
        LinearLayout col = Ui.col(this);
        col.setBackgroundColor(Ui.SURFACE); // 25 暖白
        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 6));
        Button back = new Button(this);
        back.setText("‹");
        back.setTextSize(22);
        back.setTextColor(Ui.INK);
        back.setBackgroundColor(Color.TRANSPARENT);
        back.setOnClickListener(v -> finish());
        top.addView(back);
        top.addView(Ui.text(this, "设置与管理", 18, Ui.INK, true));
        col.addView(top, Ui.lpw(this, 0));
        LinearLayout tabs = Ui.row(this);
        tabs.setPadding(Ui.dp(this, 14), Ui.dp(this, 4), Ui.dp(this, 14), Ui.dp(this, 8));
        String[][] defs = {{"settings", "设置"}, {"models", "模型"}, {"harness", "技能·记忆"}, {"caps", "权限能力"}, {"logs", "日志"}};
        for (String[] d : defs) {
            Button b = Ui.pill(this, d[1], page.equals(d[0]));
            b.setOnClickListener(v -> { page = d[0]; buildUi(); render(); });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
            p.rightMargin = Ui.dp(this, 8);
            tabs.addView(b, p);
        }
        col.addView(tabs, Ui.lpw(this, 0));
        ScrollView sv = new ScrollView(this);
        content = Ui.col(this);
        content.setPadding(Ui.dp(this, 18), Ui.dp(this, 8), Ui.dp(this, 18), Ui.dp(this, 28));
        sv.addView(content, new ScrollView.LayoutParams(-1, -2));
        col.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(col);
    }

    private void render() {
        content.removeAllViews();
        switch (page) {
            case "settings": renderSettings(); break;
            case "harness": renderHarness(); break;
            case "caps": renderCaps(); break;
            case "logs": renderLogs(); break;
            default: renderModels();
        }
    }

    private TextView heading(String s) {
        TextView t = Ui.text(this, s, 16, Ui.INK, true);
        content.addView(t, Ui.lpw(this, 18));
        return t;
    }

    private TextView note(String s) {
        TextView t = Ui.text(this, s, 13, Ui.MUTED, false);
        content.addView(t, Ui.lpw(this, 6));
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = Ui.col(this);
        c.setBackground(Ui.roundStroke(Color.WHITE, Ui.LINE, 16, this));
        c.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        content.addView(c, Ui.lpw(this, 10));
        return c;
    }

    // ---------------- 模型 ----------------
    private void renderModels() {
        heading("模型（多 profile，Key 加密存本机）");
        note("OpenAI 格式 /chat/completions。Key 用 AndroidKeyStore AES-GCM 加密、掩码显示、不写日志。内核 Koog 1.5.0。");
        long defaultId = 0;
        try { defaultId = Long.parseLong(store.kv("default_profile", "0")); }
        catch (Exception ignored) {}
        for (ModelProfiles.Profile p : profiles.profiles()) {
            LinearLayout c = card();
            boolean isDefault = p.id == defaultId
                    || (defaultId == 0 && p == profiles.profiles().get(0));
            c.addView(Ui.text(this, (isDefault ? "● " : "○ ") + p.name + " · " + p.model
                    + (isDefault ? "（默认）" : ""), 15, Ui.INK, true));
            c.addView(Ui.text(this, p.baseUrl + "\nKey：" + (profiles.apiKey(p).isEmpty() ? "未填" : profiles.maskedKey(p)), 13, Ui.MUTED, false),
                    Ui.lpw(this, 4));
            TextView testResult = Ui.text(this, "", 13, Ui.MUTED, false);
            LinearLayout row = Ui.row(this);
            Button use = Ui.pill(this, "设为默认", false);
            use.setOnClickListener(v -> {
                store.kvPut("default_profile", String.valueOf(p.id));
                render(); toast("已设为默认模型：" + p.name);
            });
            row.addView(use);
            Button edit = Ui.pill(this, "编辑", false);
            edit.setOnClickListener(v -> editProfile(p));
            LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(-2, -2);
            ep.leftMargin = Ui.dp(this, 8);
            row.addView(edit, ep);
            Button test = Ui.pill(this, "测试连接", false);
            test.setOnClickListener(v -> testProfile(p, testResult));
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-2, -2);
            tp.leftMargin = Ui.dp(this, 8);
            row.addView(test, tp);
            Button del = Ui.pill(this, "删除", false);
            del.setOnClickListener(v -> {
                if (profiles.profiles().size() <= 1) { toast("至少保留一个模型"); return; }
                profiles.delete(p.id); render();
            });
            LinearLayout.LayoutParams dp2 = new LinearLayout.LayoutParams(-2, -2);
            dp2.leftMargin = Ui.dp(this, 8);
            row.addView(del, dp2);
            c.addView(row, Ui.lpw(this, 10));
            c.addView(testResult, Ui.lpw(this, 6));
        }
        Button add = Ui.pill(this, "＋ 添加自定义模型", true);
        add.setOnClickListener(v -> editProfile(null));
        content.addView(add, Ui.lpw(this, 12));

        heading("联网搜索服务（可选）");
        note("填搜索 API 地址（可用 {q} 占位，如 https://api.search.brave.com/res/v1/web/search?q={q}）与 Key。未配置时 web_search 会明确提示，不编造结果。");
        EditText searchUrl = Ui.input(this, "搜索接口地址", profiles.searchEndpoint());
        content.addView(searchUrl, Ui.lpw(this, 8));
        EditText searchKey = Ui.input(this, "搜索 Key（留空不改）", "");
        searchKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        content.addView(searchKey, Ui.lpw(this, 8));
        Button saveSearch = Ui.pill(this, "保存搜索配置", true);
        saveSearch.setOnClickListener(v -> {
            profiles.saveSearch(searchUrl.getText().toString(),
                    searchKey.getText().toString().isEmpty() ? null : searchKey.getText().toString());
            toast("搜索配置已保存");
        });
        content.addView(saveSearch, Ui.lpw(this, 10));

        heading("MCP 服务器（可选，Streamable HTTP）");
        note("填 MCP 服务 URL（JSON-RPC over HTTP）与可选 Bearer Key。stdio 型 MCP 在手机上跑不了。");
        EditText mcpUrl = Ui.input(this, "MCP URL", profiles.mcpUrl());
        content.addView(mcpUrl, Ui.lpw(this, 8));
        EditText mcpKey = Ui.input(this, "MCP Key（留空不改）", "");
        mcpKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        content.addView(mcpKey, Ui.lpw(this, 8));
        Button saveMcp = Ui.pill(this, "保存 MCP 配置", true);
        saveMcp.setOnClickListener(v -> {
            profiles.saveMcp(mcpUrl.getText().toString(),
                    mcpKey.getText().toString().isEmpty() ? null : mcpKey.getText().toString());
            toast("MCP 配置已保存");
        });
        content.addView(saveMcp, Ui.lpw(this, 10));
    }

    private void editProfile(ModelProfiles.Profile existing) {
        LinearLayout form = Ui.col(this);
        form.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), 0);
        EditText name = Ui.input(this, "名称，如 默认模型", existing == null ? "" : existing.name);
        EditText url = Ui.input(this, "接口地址（OpenAI 兼容）", existing == null ? ModelDefaults.DEFAULT_BASE_URL : existing.baseUrl);
        EditText model = Ui.input(this, "模型名", existing == null ? ModelDefaults.DEFAULT_MODEL : existing.model);
        EditText key = Ui.input(this, existing != null && !profiles.apiKey(existing).isEmpty() ? "Key（留空不改）" : "API Key", "");
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        form.addView(name, Ui.lpw(this, 8));
        form.addView(url, Ui.lpw(this, 8));
        form.addView(model, Ui.lpw(this, 8));
        form.addView(key, Ui.lpw(this, 8));
        new AlertDialog.Builder(this).setTitle(existing == null ? "添加模型" : "编辑模型")
                .setView(form)
                .setPositiveButton("保存", (d, w) -> {
                    ModelProfiles.Profile p = existing == null ? new ModelProfiles.Profile() : existing;
                    p.name = name.getText().toString().trim();
                    p.baseUrl = url.getText().toString().trim();
                    p.model = model.getText().toString().trim();
                    profiles.save(p, key.getText().toString().isEmpty() ? null : key.getText().toString());
                    render();
                    toast("模型已保存");
                })
                .setNegativeButton("取消", null).show();
    }

    private void testProfile(ModelProfiles.Profile p) { testProfile(p, null); }

    private void testProfile(ModelProfiles.Profile p, TextView out) {
        if (out != null) out.setText("测试连接中…");
        else toast("测试中…");
        new Thread(() -> {
            String r;
            try { r = new OpenAiModel(p.baseUrl, profiles.apiKey(p), p.model).testConnection(); }
            catch (Exception e) { r = "连接失败：" + e.getMessage(); }
            String msg = r;
            runOnUiThread(() -> { if (out != null) out.setText(msg); toast(msg); });
        }).start();
    }

    // ---------------- 设置（Figma29） ----------------
    private void renderSettings() {
        heading("模型与 API");
        ModelProfiles.Profile def = profiles.profile(0);
        try {
            long did = Long.parseLong(store.kv("default_profile", "0"));
            if (did > 0) def = profiles.profile(did);
        } catch (Exception ignored) {}
        LinearLayout mc = card();
        mc.addView(Ui.text(this, def.name + " · " + def.model, 15, Ui.INK, true));
        mc.addView(Ui.text(this, def.baseUrl + "\nKey："
                + (profiles.apiKey(def).isEmpty() ? "未配置" : profiles.maskedKey(def))
                + "（掩码显示，AndroidKeyStore AES-GCM 加密存本机，不写日志）",
                13, Ui.MUTED, false), Ui.lpw(this, 4));
        Button goModels = Ui.pill(this, "切换 / 自定义模型与 Key", true);
        goModels.setOnClickListener(v -> { page = "models"; buildUi(); render(); });
        mc.addView(goModels, Ui.lpw(this, 10));

        heading("远程控制");
        com.lucian.agentcontainer.remote.RemoteServer rs =
                com.lucian.agentcontainer.remote.RemoteServer.get(this);
        LinearLayout rc = card();
        rc.addView(Ui.text(this, rs.statusText(), 14, Ui.INK, false));
        rc.addView(Ui.text(this, "开启后同局域网设备凭配对令牌发指令；危险动作仍在本机确认，60s 超时拒绝。令牌只显示一次。",
                13, Ui.MUTED, false), Ui.lpw(this, 4));
        LinearLayout rrow = Ui.row(this);
        Button toggle = Ui.pill(this, rs.isRunning() ? "关闭远程" : "开启远程", true);
        toggle.setOnClickListener(v -> {
            if (rs.isRunning()) { rs.stop(); render(); toast("远程已关闭"); }
            else {
                com.lucian.agentcontainer.remote.RemoteServer.StartResult sr = rs.start();
                if (sr.ok) {
                    new AlertDialog.Builder(this).setTitle("远程控制已开启")
                            .setMessage(sr.message + "\n配对令牌（只显示一次）：\n" + sr.token)
                            .setPositiveButton("已记录，关闭", (d, w) -> render()).show();
                } else toast(sr.message);
            }
        });
        rrow.addView(toggle);
        Button revoke = Ui.pill(this, "撤销令牌", false);
        revoke.setOnClickListener(v -> { rs.revoke(); render(); toast("令牌已撤销"); });
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-2, -2);
        rp.leftMargin = Ui.dp(this, 8);
        rrow.addView(revoke, rp);
        rc.addView(rrow, Ui.lpw(this, 10));

        heading("审批可控");
        LinearLayout ac = card();
        String mode = store.kv("approval_mode", "每次确认");
        ac.addView(Ui.text(this, "危险动作审批：" + mode, 15, Ui.INK, true));
        ac.addView(Ui.text(this, "每次确认=所有危险动作逐次弹卡；同类记住=本会话同类动作批准一次后不再问（装入/付款永不记住）。拒绝不是失败，步骤会标注已跳过。",
                13, Ui.MUTED, false), Ui.lpw(this, 4));
        LinearLayout arow = Ui.row(this);
        for (String m : new String[]{"每次确认", "同类记住"}) {
            Button b = Ui.pill(this, m, m.equals(mode));
            b.setOnClickListener(v -> { store.kvPut("approval_mode", m); render(); });
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
            bp.rightMargin = Ui.dp(this, 8);
            arow.addView(b, bp);
        }
        ac.addView(arow, Ui.lpw(this, 10));

        heading("外观");
        LinearLayout oc = card();
        String appearance = store.kv("appearance", "暖白");
        oc.addView(Ui.text(this, "主题：" + appearance + "（Claude 暖白 + 陶土橙）", 15, Ui.INK, true));
        oc.addView(Ui.text(this, "当前提供暖白/纯白两种浅色；深色主题未实现，不做假开关。桌面跟随宿主壁纸不变。",
                13, Ui.MUTED, false), Ui.lpw(this, 4));
        LinearLayout orow = Ui.row(this);
        for (String m : new String[]{"暖白", "纯白"}) {
            Button b = Ui.pill(this, m, m.equals(appearance));
            b.setOnClickListener(v -> { store.kvPut("appearance", m); buildUi(); render(); });
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
            bp.rightMargin = Ui.dp(this, 8);
            orow.addView(b, bp);
        }
        oc.addView(orow, Ui.lpw(this, 10));

        heading("清除数据");
        LinearLayout cc = card();
        cc.addView(Ui.text(this, "只清容器内数据，不动宿主原 App。", 13, Ui.MUTED, false));
        LinearLayout crow = Ui.row(this);
        Button clearMem = Ui.pill(this, "清空记忆", false);
        clearMem.setOnClickListener(v -> confirmClear("清空全部跨会话记忆？",
                () -> { store.clearMemories(); toast("记忆已清空"); }));
        crow.addView(clearMem);
        Button clearLog = Ui.pill(this, "清空日志", false);
        clearLog.setOnClickListener(v -> confirmClear("清空运行日志？",
                () -> { AppLog.clear(); toast("日志已清空"); }));
        LinearLayout.LayoutParams cp2 = new LinearLayout.LayoutParams(-2, -2);
        cp2.leftMargin = Ui.dp(this, 8);
        crow.addView(clearLog, cp2);
        Button clearAtt = Ui.pill(this, "清附件缓存", false);
        clearAtt.setOnClickListener(v -> confirmClear("删除工作区 attachments/ 全部附件？",
                () -> toast("已删附件 " + deleteDir(new File(getFilesDir(), "workspace/attachments")) + " 个")));
        LinearLayout.LayoutParams cp3 = new LinearLayout.LayoutParams(-2, -2);
        cp3.leftMargin = Ui.dp(this, 8);
        crow.addView(clearAtt, cp3);
        cc.addView(crow, Ui.lpw(this, 10));

        heading("关于");
        LinearLayout about = card();
        String ver = "?";
        try {
            android.content.pm.PackageInfo pi = getPackageManager()
                    .getPackageInfo(getPackageName(), 0);
            ver = pi.versionName + "（versionCode " + pi.versionCode + "）";
        } catch (Exception ignored) {}
        about.addView(Ui.text(this, "Agent 容器 " + ver + "\n引擎：" + Engine.status()
                + "\n虚拟化引擎 NewBlackbox（Apache-2.0）；模型内核 Koog 1.5.0。"
                + "\nKey/令牌加密或哈希存储，不写日志、不进源码包。", 13, Ui.MUTED, false));
    }

    private void confirmClear(String msg, Runnable action) {
        new AlertDialog.Builder(this).setTitle("确认清除").setMessage(msg)
                .setPositiveButton("确认清除", (d, w) -> action.run())
                .setNegativeButton("取消", null).show();
    }

    private int deleteDir(File dir) {
        int n = 0;
        File[] kids = dir.listFiles();
        if (kids != null) for (File k : kids) if (k.isFile() && k.delete()) n++;
        return n;
    }

    // ---------------- 技能/记忆/定时/文件 ----------------
    private void renderHarness() {
        heading("技能 / 提示词模板");
        note("启用后注入系统提示；声明工具白名单的技能会限制可用工具类别。技能不能绕过危险确认。");
        for (Store.Skill sk : store.skills()) {
            LinearLayout c = card();
            LinearLayout row = Ui.row(this);
            row.addView(Ui.text(this, sk.name, 15, Ui.INK, true), new LinearLayout.LayoutParams(0, -2, 1));
            Switch sw = new Switch(this);
            sw.setChecked(sk.enabled);
            sw.setOnCheckedChangeListener((b, checked) -> store.saveSkill(sk.id, sk.name, sk.prompt, sk.tools, checked));
            row.addView(sw);
            c.addView(row);
            c.addView(Ui.text(this, sk.prompt + (sk.tools.isEmpty() ? "" : "\n工具：" + sk.tools), 13, Ui.MUTED, false),
                    Ui.lpw(this, 4));
        }
        Button addSkill = Ui.pill(this, "＋ 添加技能", true);
        addSkill.setOnClickListener(v -> {
            LinearLayout form = Ui.col(this);
            form.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), 0);
            EditText name = Ui.input(this, "技能名", "");
            EditText prompt = Ui.input(this, "提示词", "");
            EditText tools = Ui.input(this, "工具白名单（guest,file,web,script…可空）", "");
            form.addView(name, Ui.lpw(this, 8));
            form.addView(prompt, Ui.lpw(this, 8));
            form.addView(tools, Ui.lpw(this, 8));
            new AlertDialog.Builder(this).setTitle("添加技能").setView(form)
                    .setPositiveButton("保存", (d, w) -> {
                        store.saveSkill(0, name.getText().toString(), prompt.getText().toString(),
                                tools.getText().toString(), true);
                        render();
                    }).setNegativeButton("取消", null).show();
        });
        content.addView(addSkill, Ui.lpw(this, 12));

        heading("跨会话记忆");
        List<String[]> memories = store.memories();
        if (memories.isEmpty()) note("暂无记忆。聊天里让 Agent「记住…」即可。");
        for (String[] m : memories) {
            LinearLayout c = card();
            c.addView(Ui.text(this, m[1], 14, Ui.INK, false));
            Button del = Ui.pill(this, "删除", false);
            del.setOnClickListener(v -> { store.deleteMemory(Long.parseLong(m[0])); render(); });
            c.addView(del, Ui.lpw(this, 8));
        }
        if (!memories.isEmpty()) {
            Button clear = Ui.pill(this, "清空全部记忆", false);
            clear.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("清空记忆")
                    .setMessage("删除全部跨会话记忆？").setPositiveButton("清空", (d, w) -> {
                        store.clearMemories(); render();
                    }).setNegativeButton("取消", null).show());
            content.addView(clear, Ui.lpw(this, 10));
        }

        heading("定时任务");
        note("到点发通知，打开 Agent 自动执行。省电策略可能延迟或杀后台，不保证准时常驻。");
        List<Store.Schedule> schedules = store.schedules();
        if (schedules.isEmpty()) note("暂无定时任务。聊天里说「每天9点提醒我…」让 Agent 建。");
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA);
        for (Store.Schedule s : schedules) {
            LinearLayout c = card();
            LinearLayout row = Ui.row(this);
            row.addView(Ui.text(this, s.title, 15, Ui.INK, true), new LinearLayout.LayoutParams(0, -2, 1));
            Switch sw = new Switch(this);
            sw.setChecked(s.enabled);
            sw.setOnCheckedChangeListener((b, checked) -> {
                s.enabled = checked;
                store.saveSchedule(s);
                Scheduler.arm(this, s);
            });
            row.addView(sw);
            c.addView(row);
            c.addView(Ui.text(this, fmt.format(new java.util.Date(s.triggerAt))
                    + (s.repeatMs > 0 ? " · 每天" : "") + "\n" + s.prompt
                    + (s.lastResult.isEmpty() ? "" : "\n" + s.lastResult), 13, Ui.MUTED, false), Ui.lpw(this, 4));
            Button del = Ui.pill(this, "删除", false);
            del.setOnClickListener(v -> {
                Scheduler.cancel(this, s.id);
                store.deleteSchedule(s.id);
                render();
            });
            c.addView(del, Ui.lpw(this, 8));
        }

        heading("文件工作区");
        Workspace ws = new Workspace(new File(getFilesDir(), "workspace"));
        note(ws.list(""));
        note("工作区在宿主私有沙盒内；附件存 attachments/。容器外文件需经附件导入。");
    }

    // ---------------- 权限与能力 ----------------
    private void renderCaps() {
        heading("权限清单（容器内）");
        note("已拿到（虚拟系统内，Agent 工具）：控件树全量读取、任意控件点击/输入/滑动/返回、"
                + "任意页面直达（含未导出）、深链接、发广播、调 Provider（查/增/改/删/call）、"
                + "虚拟权限授予、guest 数据目录列举与文件读。危险动作执行前聊天内确认。\n\n"
                + "受限：自绘画面（游戏/Flutter 自绘）无原生控件，只能读到表面层；WebView 给文本层；"
                + "虚拟授权的真实硬件能力需宿主本身持有对应权限；guest 文件读 1MB 上限、越界防护。\n\n"
                + "拿不到：签名级/系统级权限、容器外 App 私有数据、任意系统 shell、后台常驻保证。"
                + "微信类 App 可能检测虚拟环境，登录风控/封号、推送/相机/支付/WebView 可能异常，不保证可用。");
        Button req = Ui.pill(this, "申请宿主常用权限", true);
        req.setOnClickListener(v -> requestPermissions(new String[]{
                android.Manifest.permission.CAMERA, android.Manifest.permission.RECORD_AUDIO,
                android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.READ_CONTACTS,
                android.Manifest.permission.READ_EXTERNAL_STORAGE, "android.permission.POST_NOTIFICATIONS"}, 7));
        content.addView(req, Ui.lpw(this, 12));
        note("宿主拿到真实权限后，虚拟授予给 guest 才有真实能力。壁纸同步需存储权限，拿不到时用内置渐变壁纸。");

        heading("Harness 能力清单");
        note("可做：多会话（独立上下文/目标App/模型）、Koog 工具调用循环、guest 全权限控制、"
                + "文件工作区、联网搜索（配服务后）/抓网页、受限沙盒脚本、跨会话记忆、任务清单、"
                + "附件图片/文件、Markdown/代码渲染、定时任务、技能模板、多模型切换、MCP（HTTP）。\n\n"
                + "受限：脚本不能跑系统命令/访问文件网络；搜索需自备服务 Key；图片理解取决于模型多模态；"
                + "定时受省电策略影响；MCP 仅 Streamable HTTP，stdio 型做不到；"
                + "模型整段返回后渐进呈现（工具步骤实时）。\n\n"
                + "做不到：任意 shell、后台常驻保证、绕风控/代登录/绕验证码。");
    }

    private void renderLogs() {
        heading("运行日志");
        TextView t = Ui.text(this, AppLog.dump(), 12, Ui.MUTED, false);
        t.setTypeface(android.graphics.Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        content.addView(t, Ui.lpw(this, 8));
        Button clear = Ui.pill(this, "清空日志", false);
        clear.setOnClickListener(v -> { AppLog.clear(); render(); });
        content.addView(clear, Ui.lpw(this, 12));
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}
