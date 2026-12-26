package com.lucian.agentcontainer.agent;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.TextView;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 进程内 Agent 服务：宿主 Application 在每个进程（主进程/引擎 stub 客人进程）启动本服务。
 * guest Activity 真实运行在 stub 进程内，其 decorView 只能在本进程读取——宿主 UI 进程读不到，
 * 因此宿主通过抽象 Unix socket（同 uid）把指令发到客人进程，由本服务在主线程遍历控件树并执行。
 * 注册表：filesDir/agent-servers/<pid>.json（socket 名 + 进程名 + guest 包名，周期刷新）。
 */
public final class GuestAgentServer {
    private static final String TAG = "AgentContainer";
    /** 注册多通道之广播探活：宿主发 PROBE，客人进程回 HERE（带 socket/pid/guest）。 */
    public static final String ACTION_PROBE = "com.lucian.agentcontainer.AGENT_PROBE";
    public static final String ACTION_HERE = "com.lucian.agentcontainer.AGENT_HERE";
    private static boolean started;
    private static Context appCtx;
    private static volatile String guestHint = "";
    private static volatile String boundPkgSocket = "";
    private static boolean probeReceiverRegistered;
    /** v0.4.8 ANR/freezer 监测：主线程心跳时间戳（Handler 周期更新；主线程堵死则停滞）。 */
    private static volatile long mainBeatTs = 0;
    private static volatile long registrySeq = 0;
    private static boolean mainBeatStarted;
    /** WebView innerText 异步缓存（identityHashCode→文本），不在主线程 latch 等待。 */
    private static final java.util.Map<Integer, String> webTextCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    private GuestAgentServer() {}

    public static synchronized void start(Context ctx) {
        if (appCtx == null && ctx != null) appCtx = ctx.getApplicationContext();
        registerProbeReceiver();
        startMainBeat();
        if (started) return;
        started = true;
        Thread t = new Thread(() -> serve(socketName()), "agent-server");
        t.setDaemon(true);
        t.start();
        Thread reg = new Thread(GuestAgentServer::registerLoop, "agent-registry");
        reg.setDaemon(true);
        reg.start();
        Log.i(TAG, "Agent 服务启动中 pid=" + Process.myPid() + " process=" + processName()
                + " guestHint=" + guestHint + " abi=" + android.os.Build.SUPPORTED_ABIS[0]
                + " 64bit=" + Process.is64Bit());
    }

    /**
     * 引擎 bindApplication 后由 Bcore 反射调用（v0.4.7）：明确本进程承载的 guest 包名，
     * 不再只靠 getAppPackageName 猜；同时绑定确定性包名 socket 供宿主直探。
     */
    public static synchronized void setGuestPackageHint(String pkg, Context ctx) {
        if (pkg != null && !pkg.isEmpty()) guestHint = pkg;
        start(ctx);
        ensurePkgSocket();
        Log.i(TAG, "Agent 服务 guestHint=" + guestHint + " pkgSocket=" + boundPkgSocket);
    }

    private static synchronized void ensurePkgSocket() {
        String guest = guestPackage();
        if (guest == null || guest.isEmpty()) return;
        // v0.4.17：仅主进程绑包名 socket，子进程（如美团 :PinProcess）
        // 只走 pid socket+注册表，避免子进程先绑抢答无 Activity
        String proc = processName();
        if (!proc.isEmpty() && !proc.equals(guest)) return;
        String name = GuestHeal.pkgSocketName(guest);
        if (name.equals(boundPkgSocket)) return;
        boundPkgSocket = name;
        Thread t = new Thread(() -> serve(name), "agent-server-pkg");
        t.setDaemon(true);
        t.start();
    }

    private static synchronized void registerProbeReceiver() {
        if (probeReceiverRegistered || appCtx == null) return;
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    String target = intent.getStringExtra("targetPkg");
                    String guest = guestPackage();
                    Log.i(TAG, "收到 Agent 探活广播 target=" + target + " 本进程 guest=" + guest);
                    if (target != null && !target.isEmpty() && !target.equals(guest)) return;
                    ensurePkgSocket();
                    Intent reply = new Intent(ACTION_HERE);
                    reply.putExtra("socket", socketName());
                    reply.putExtra("pkgSocket", boundPkgSocket);
                    reply.putExtra("pid", Process.myPid());
                    reply.putExtra("guestPackage", guest);
                    reply.putExtra("process", processName());
                    try { context.sendBroadcast(reply); } catch (Throwable e) {
                        Log.w(TAG, "探活回广播失败", e);
                    }
                }
            };
            appCtx.registerReceiver(receiver, new IntentFilter(ACTION_PROBE));
            probeReceiverRegistered = true;
        } catch (Throwable e) {
            Log.w(TAG, "注册探活广播接收器失败（广播通道不可用，socket/注册表仍在）", e);
        }
    }

    /** 主线程心跳：每 2s 在主线程更新时间戳；ANR/冻结时停滞，宿主据此归因。 */
    private static synchronized void startMainBeat() {
        if (mainBeatStarted) return;
        mainBeatStarted = true;
        try {
            Handler h = new Handler(Looper.getMainLooper());
            Runnable beat = new Runnable() {
                @Override public void run() {
                    mainBeatTs = System.currentTimeMillis();
                    h.postDelayed(this, com.lucian.agentcontainer.harness.AnrLogic.MAIN_BEAT_PERIOD_MS);
                }
            };
            h.post(beat);
        } catch (Throwable e) {
            Log.w(TAG, "主线程心跳启动失败", e);
        }
    }

    public static long mainBeatAgeMs() {
        return mainBeatTs <= 0 ? -1 : Math.max(0, System.currentTimeMillis() - mainBeatTs);
    }

    public static String socketName() { return "agentcontainer-agent-" + Process.myPid(); }

    private static void serve(String name) {
        try (LocalServerSocket server = new LocalServerSocket(name)) {
            Log.i(TAG, "Agent 服务已启动 " + name + " 进程=" + processName() + " guest=" + guestPackage());
            while (true) {
                try (LocalSocket client = server.accept()) {
                    handle(client);
                } catch (Throwable e) {
                    Log.w(TAG, "Agent 服务处理请求失败", e);
                }
            }
        } catch (Throwable e) {
            // 包名 socket 可能已被同 guest 另一进程绑定，属正常竞争，pid socket 仍可用
            Log.w(TAG, "Agent 服务 socket 绑定失败 " + name + "（" + e.getMessage() + "）");
            if (name.equals(boundPkgSocket)) boundPkgSocket = "";
        }
    }

    private static String lastRegGuest = null;

    private static void registerLoop() {
        while (true) {
            try {
                String guest = guestPackage();
                ensurePkgSocket();
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("pid", Process.myPid());
                m.put("socket", socketName());
                m.put("pkgSocket", boundPkgSocket);
                m.put("process", processName());
                m.put("guestPackage", guest);
                m.put("activityPackage", activityPackage());
                m.put("ts", System.currentTimeMillis());
                m.put("mainBeatTs", mainBeatTs);
                m.put("seq", ++registrySeq);
                String json = Json.write(m);
                int wrote = 0;
                for (File dir : registryDirs(guest)) {
                    try {
                        dir.mkdirs();
                        try (FileWriter w = new FileWriter(new File(dir, Process.myPid() + ".json"))) {
                            w.write(json);
                        }
                        wrote++;
                    } catch (Throwable e) {
                        Log.w(TAG, "注册表写入失败 " + dir + "：" + e.getMessage());
                    }
                }
                if (!guest.equals(lastRegGuest)) {
                    lastRegGuest = guest;
                    Log.i(TAG, "Agent 服务注册 guest=" + guest + " process=" + processName()
                            + " socket=" + socketName() + " 写入目录数=" + wrote);
                }
            } catch (Throwable ignored) {}
            try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
        }
    }

    /** 注册表目录（多写防路径不一致）：filesDir（客人进程内可能被引擎 IO 重定向到虚拟
     *  数据目录）、虚拟根 agent-servers、虚拟 guest 数据目录 files/agent-servers。
     *  宿主侧 GuestBridge 全部扫描。虚拟根路径含 /blackbox/，引擎重定向规则对其放行。 */
    static List<File> registryDirs(String guest) {
        List<File> dirs = new ArrayList<>();
        try { dirs.add(new File(appCtx.getFilesDir(), "agent-servers")); } catch (Throwable ignored) {}
        try {
            File parent = appCtx.getCacheDir().getParentFile();
            File virtualRoot = new File(parent, "blackbox");
            dirs.add(new File(virtualRoot, "agent-servers"));
            if (guest != null && !guest.isEmpty() && !guest.equals(appCtx.getPackageName())) {
                dirs.add(new File(virtualRoot, "data/user/0/" + guest + "/files/agent-servers"));
            }
        } catch (Throwable ignored) {}
        return dirs;
    }

    static String processName() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object name = at.getMethod("currentProcessName").invoke(null);
            if (name != null) return String.valueOf(name);
        } catch (Throwable ignored) {}
        return "";
    }

    /** 当前进程承载的 guest 包名：引擎 hint 优先，其次 BActivityThread，主进程返回宿主包名。 */
    static String guestPackage() {
        if (guestHint != null && !guestHint.isEmpty()) return guestHint;
        try {
            Class<?> bat = Class.forName("top.niunaijun.blackbox.app.BActivityThread");
            Object pkg = bat.getMethod("getAppPackageName").invoke(null);
            if (pkg != null && !String.valueOf(pkg).isEmpty()) return String.valueOf(pkg);
        } catch (Throwable ignored) {}
        try { return appCtx.getPackageName(); } catch (Throwable e) { return ""; }
    }

    /** 当前 Activity 所属包名（ping 证据之一，Activity 类名包前缀不可靠时返回空）。 */
    static String activityPackage() {
        try {
            Activity act = currentActivity();
            if (act != null) return act.getPackageName();
        } catch (Throwable ignored) {}
        return "";
    }

    private static void handle(LocalSocket client) throws Exception {
        BufferedReader r = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
        String line = r.readLine();
        Map<String, Object> resp = new LinkedHashMap<>();
        try {
            Map<String, Object> req = Json.castMap(Json.parse(line == null ? "{}" : line));
            String cmd = Json.str(req, "cmd", "");
            resp.put("ok", true);
            resp.put("pid", Process.myPid());
            resp.put("process", processName());
            resp.put("guestPackage", guestPackage());
            resp.put("activityPackage", activityPackage());
            resp.put("pkgSocket", boundPkgSocket);
            resp.put("mainBeatTs", mainBeatTs);
            resp.put("mainBeatAgeMs", mainBeatAgeMs());
            switch (cmd) {
                case "ping": resp.put("result", "pong"); break;
                case "tree": resp.put("result", onMain(GuestAgentServer::treeJson)); break;
                case "click": resp.put("result", onMain(() -> click(req))); break;
                case "input": resp.put("result", onMain(() -> input(req))); break;
                case "swipe": resp.put("result", onMain(() -> swipe(req))); break;
                case "back": resp.put("result", onMain(GuestAgentServer::back)); break;
                case "key": resp.put("result", onMain(() -> key(req))); break;
                case "broadcast": resp.put("result", broadcast(req)); break;
                case "provider": resp.put("result", provider(req)); break;
                default: resp.put("ok", false); resp.put("error", "未知命令 " + cmd);
            }
        } catch (Throwable e) {
            resp.put("ok", false);
            resp.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        OutputStream os = client.getOutputStream();
        os.write((Json.write(resp) + "\n").getBytes(StandardCharsets.UTF_8));
        os.flush();
    }

    private interface MainTask { Object run() throws Exception; }

    private static Object onMain(MainTask task) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return task.run();
        Object[] box = new Object[1];
        Throwable[] err = new Throwable[1];
        CountDownLatch latch = new CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(() -> {
            try { box[0] = task.run(); } catch (Throwable e) { err[0] = e; }
            latch.countDown();
        });
        if (!latch.await(com.lucian.agentcontainer.harness.AnrLogic.MAIN_TASK_TIMEOUT_MS,
                TimeUnit.MILLISECONDS)) {
            // v0.4.8：明确 ANR 嫌疑信号，宿主据此降级而非高频重试压主线程
            throw new IllegalStateException("主线程执行超时（ANR 嫌疑：guest 主线程 "
                    + (com.lucian.agentcontainer.harness.AnrLogic.MAIN_TASK_TIMEOUT_MS / 1000)
                    + "s 无响应，主线程心跳年龄 " + mainBeatAgeMs() + "ms）");
        }
        if (err[0] != null) throw new Exception(err[0].getMessage());
        return box[0];
    }

    /** 当前 guest Activity（v0.4.10 残留页根除）：收集全部 Activity 记录，
     *  按 GuestHeal.chooseActivityIndex 选择——跳过 finishing/destroyed 与
     *  包名明确不是本 guest 的残留页（stub 复用时上一个 guest 的 paused 页），
     *  优先未 paused 未 stopped。旧版 fallback 无条件返回残留页导致串包。 */
    static Activity currentActivity() {
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Object at = atCls.getMethod("currentActivityThread").invoke(null);
            Field f = atCls.getDeclaredField("mActivities");
            f.setAccessible(true);
            Map<?, ?> activities = (Map<?, ?>) f.get(at);
            java.util.List<Activity> acts = new ArrayList<>();
            java.util.List<String> pkgs = new ArrayList<>();
            java.util.List<Boolean> paused = new ArrayList<>();
            java.util.List<Boolean> stopped = new ArrayList<>();
            java.util.List<Boolean> finishing = new ArrayList<>();
            for (Object record : activities.values()) {
                Field af = record.getClass().getDeclaredField("activity");
                af.setAccessible(true);
                Object act = af.get(record);
                if (!(act instanceof Activity)) continue;
                Activity a = (Activity) act;
                acts.add(a);
                String pkg = "";
                try { pkg = a.getPackageName(); } catch (Throwable ignored) {}
                pkgs.add(pkg == null ? "" : pkg);
                paused.add(boolField(record, "paused"));
                stopped.add(boolField(record, "stopped"));
                finishing.add(a.isFinishing() || a.isDestroyed());
            }
            String host = "";
            try { host = appCtx.getPackageName(); } catch (Throwable ignored) {}
            int idx = GuestHeal.chooseActivityIndex(
                    pkgs.toArray(new String[0]),
                    toBoolArray(paused), toBoolArray(stopped), toBoolArray(finishing),
                    guestPackage(), host);
            return idx >= 0 ? acts.get(idx) : null;
        } catch (Throwable e) {
            Log.w(TAG, "取当前 Activity 失败", e);
            return null;
        }
    }

    private static boolean[] toBoolArray(java.util.List<Boolean> list) {
        boolean[] out = new boolean[list.size()];
        for (int i = 0; i < list.size(); i++) out[i] = Boolean.TRUE.equals(list.get(i));
        return out;
    }

    private static boolean boolField(Object o, String name) {
        try {
            Field f = o.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.getBoolean(o);
        } catch (Throwable e) { return false; }
    }

    private static Map<String, Object> treeJson() {
        Activity act = currentActivity();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("guestPackage", guestPackage());
        m.put("activityPackage", activityPackage());
        if (act == null) {
            m.put("activity", "");
            m.put("error", "当前进程无 Activity（guest 未启动或已退出，或页面在其他进程）");
            return m;
        }
        m.put("activity", act.getClass().getName());
        try { m.put("activityPackage", act.getPackageName()); } catch (Throwable ignored) {}
        View decor = act.getWindow() == null ? null : act.getWindow().getDecorView();
        if (decor == null) { m.put("error", "Activity 无 decorView"); return m; }
        int[] counter = {0};
        long startMs = System.currentTimeMillis();
        treeDeadlineMs = startMs + com.lucian.agentcontainer.harness.AnrLogic.TREE_BUDGET_MS;
        treeTruncated = false;
        Node root = combinedTree(act, counter);
        m.put("tree", root.toJson());
        m.put("windowCount", windowRoots(act).size());
        m.put("nodeCount", counter[0]);
        // v0.4.8 UI 归因诊断：宿主 UiDiag 据此判首帧/隐私弹窗/自绘/ANR
        m.put("interestingCount", root.countInteresting());
        m.put("mainBeatAgeMs", mainBeatAgeMs());
        m.put("treeMs", System.currentTimeMillis() - startMs);
        m.put("truncated", treeTruncated);
        m.put("decorW", decor.getWidth());
        m.put("decorH", decor.getHeight());
        return m;
    }

    private static volatile long treeDeadlineMs;
    private static volatile boolean treeTruncated;

    /** v0.4.17 G4：全部窗口根（主 decor 在前，Dialog/PopupWindow 在后）。
     *  隐私/登录弹窗、Chrome 菜单/权限/下载提示多为独立 Window，
     *  只读 decorView 永远读不到弹窗文字、点不到同意/跳过。 */
    private static java.util.List<View> windowRoots(Activity act) {
        java.util.List<View> roots = new ArrayList<>();
        View decor = act.getWindow() == null ? null : act.getWindow().getDecorView();
        if (decor != null) roots.add(decor);
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object inst = wmg.getMethod("getInstance").invoke(null);
            Field f = wmg.getDeclaredField("mViews");
            f.setAccessible(true);
            Object views = f.get(inst);
            if (views instanceof java.util.List) {
                for (Object o : (java.util.List<?>) views) {
                    if (o instanceof View && o != decor
                            && ((View) o).getVisibility() == View.VISIBLE
                            && !roots.contains(o)) roots.add((View) o);
                }
            }
        } catch (Throwable e) {
            Log.w(TAG, "枚举窗口失败（只读 decorView）", e);
        }
        return roots;
    }

    /** 合并树：decor 为根，其余窗口根作子节点追加（index 与 findViewCombined 同序）。 */
    private static Node combinedTree(Activity act, int[] counter) {
        java.util.List<View> roots = windowRoots(act);
        Node root = toNode(roots.get(0), "0", counter, act);
        root.window = 0;
        for (int i = 1; i < roots.size(); i++) {
            Node extra = toNode(roots.get(i), "w" + i, counter, act);
            markWindow(extra, i);
            if (extra.note.isEmpty()) extra.note = "window-" + i + "（Dialog/Popup 独立窗口）";
            root.children.add(extra);
        }
        return root;
    }

    private static void markWindow(Node n, int w) {
        n.window = w;
        for (Node c : n.children) markWindow(c, w);
    }

    private static View findViewCombined(Activity act, int targetIndex) {
        int[] counter = {0};
        for (View root : windowRoots(act)) {
            View r = findView(root, targetIndex, counter);
            if (r != null) return r;
        }
        return null;
    }

    private static Node toNode(View v, String path, int[] counter, Activity act) {
        Node n = new Node();
        n.index = counter[0]++;
        n.path = path;
        n.cls = v.getClass().getSimpleName();
        n.visible = v.getVisibility() == View.VISIBLE;
        n.enabled = v.isEnabled();
        n.clickable = v.isClickable() || v.hasOnClickListeners();
        n.scrollable = v.canScrollVertically(1) || v.canScrollVertically(-1)
                || v.canScrollHorizontally(1) || v.canScrollHorizontally(-1);
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        n.bounds = new int[]{loc[0], loc[1], loc[0] + v.getWidth(), loc[1] + v.getHeight()};
        if (v.getId() != View.NO_ID) {
            try { n.id = act.getResources().getResourceEntryName(v.getId()); } catch (Throwable ignored) {}
        }
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            n.text = t == null ? "" : t.toString();
            // v0.4.9 占位 hint：搜索框占位文字在 hint 里不在 text 里，
            // 不采集则占位入口/输入框识别不到。text 空时 hint 进 desc。
            if (n.text.isEmpty()) {
                CharSequence hint = ((TextView) v).getHint();
                if (hint != null && hint.length() > 0) n.desc = hint.toString();
            }
            n.editable = v instanceof EditText;
            if (v instanceof android.widget.CompoundButton) n.checked = ((android.widget.CompoundButton) v).isChecked();
        }
        CharSequence desc = v.getContentDescription();
        // v0.4.10：contentDescription 为空时保留 hint 占位（旧版无条件覆盖，
        // 淘宝搜索占位文字被抹掉，入口/输入框识别不到）
        if (desc != null && desc.length() > 0) n.desc = desc.toString();
        String fullCls = v.getClass().getName();
        if (v instanceof WebView) {
            n.note = "webview: " + webText((WebView) v);
        } else if (fullCls.contains("FlutterView") || fullCls.contains("FlutterSurfaceView")
                || fullCls.contains("SurfaceView") || fullCls.contains("TextureView")) {
            n.note = "opaque-surface(" + n.cls + ")：自绘画面无原生控件，控件树只能到这一层；可尝试 swipe/back/open_page";
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                // v0.4.8 ANR 防护：遍历预算（节点数/主线程耗时）超限截断剩余子树，
                // 不为读一棵大树把 guest 主线程堵到 ANR；截断如实标注。
                if (com.lucian.agentcontainer.harness.AnrLogic.treeBudgetExceeded(
                        counter[0], System.currentTimeMillis() - (treeDeadlineMs
                                - com.lucian.agentcontainer.harness.AnrLogic.TREE_BUDGET_MS))) {
                    treeTruncated = true;
                    n.note = (n.note.isEmpty() ? "" : n.note + " ")
                            + "tree-truncated(预算截断，剩余子控件未遍历)";
                    break;
                }
                n.children.add(toNode(g.getChildAt(i), path + "/" + i, counter, act));
            }
        }
        return n;
    }

    /**
     * WebView 通用文本层：读页面 innerText（截断），不做单 App 特例。
     * v0.4.8 ANR 防护：旧版在主线程 latch 等 JS 回调最长 1.5s/个 WebView，
     * 多 WebView 页面直接堵主线程。现异步求值写缓存，本次返回上次缓存
     * （首次为空并标注，下一次 snapshot 即可读到），主线程零等待。
     */
    private static String webText(WebView wv) {
        try {
            int key = System.identityHashCode(wv);
            wv.evaluateJavascript("(function(){return document.body?document.body.innerText.slice(0,1500):''})()",
                    value -> {
                        String s = value == null ? "" : value;
                        if (s.length() >= 2 && s.startsWith("\"")) {
                            try { s = String.valueOf(Json.parse(s)); } catch (Throwable ignored) {}
                        }
                        webTextCache.put(key, Node.clip(s, 1200));
                    });
            String cached = webTextCache.get(key);
            return cached == null ? "（WebView 文本异步读取中，下一次 snapshot 可见）" : cached;
        } catch (Throwable e) {
            return "（WebView 文本读取失败：" + e.getMessage() + "）";
        }
    }

    /** 按 index/path 在新鲜 View 树里回查 View（与 toNode 同序遍历）。 */
    private static View findView(View root, int targetIndex, int[] counter) {
        if (counter[0]++ == targetIndex) return root;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findView(g.getChildAt(i), targetIndex, counter);
                if (r != null) return r;
            }
        }
        return null;
    }

    private static View resolveTarget(Map<String, Object> req, Activity act) {
        View decor = act.getWindow().getDecorView();
        String text = Json.str(req, "text", "");
        String id = Json.str(req, "id", "");
        // v0.4.16 index 身份复核：带 id 时优先按 id 回查（树变化
        // index 漂移不点错）；id 查不到再退 index。
        if (!id.isEmpty()) {
            int[] counter0 = {0};
            treeDeadlineMs = System.currentTimeMillis()
                    + com.lucian.agentcontainer.harness.AnrLogic.TREE_BUDGET_MS;
            treeTruncated = false;
            Node root0 = combinedTree(act, counter0);
            Node hit0 = root0.findById(id);
            if (hit0 != null) return findViewCombined(act, hit0.index);
        }
        int index = Json.integer(req, "index", -1);
        if (index >= 0) return findViewCombined(act, index);
        int[] counter = {0};
        treeDeadlineMs = System.currentTimeMillis()
                + com.lucian.agentcontainer.harness.AnrLogic.TREE_BUDGET_MS;
        treeTruncated = false;
        Node root = combinedTree(act, counter);
        Node hit = !id.isEmpty() ? root.findById(id) : root.findByText(text);
        if (hit == null) return null;
        return findViewCombined(act, hit.index);
    }

    private static String click(Map<String, Object> req) {
        Activity act = currentActivity();
        if (act == null) return "失败：当前进程无 Activity，控件树不可达";
        View v = resolveTarget(req, act);
        if (v == null) return "失败：找不到目标控件（index/text/id 无匹配，页面可能已变化）";
        // v0.4.10 真点：mode=touch 跳过 performClick 直接分发触摸到目标中心
        // （淘宝搜索占位 performClick 祖先不跳转时，真实触摸才触发入口逻辑）
        if ("touch".equals(Json.str(req, "mode", ""))) {
            View decor0 = act.getWindow().getDecorView();
            // v0.4.16 bounds 未布局（宽/高为 0）时中心会落到 (0,y)
            // 误触返回区：沿父链找第一个有尺寸的祖先用其中心。
            View tv = v;
            for (int depth = 0; depth < 6 && (tv.getWidth() <= 0 || tv.getHeight() <= 0); depth++) {
                android.view.ViewParent p = tv.getParent();
                if (!(p instanceof View)) break;
                tv = (View) p;
            }
            int[] loc0 = new int[2]; tv.getLocationOnScreen(loc0);
            int[] dloc0 = new int[2]; decor0.getLocationOnScreen(dloc0);
            float tx = Math.max(1, loc0[0] - dloc0[0] + tv.getWidth() / 2f);
            float ty = Math.max(1, loc0[1] - dloc0[1] + tv.getHeight() / 2f);
            dispatchTap(decor0, tx, ty);
            return "已真点（触摸分发） " + describeView(v) + " @(" + (int) tx + "," + (int) ty + ")"
                    + (tv == v ? "" : "（目标 bounds 未布局，用祖先 " + describeView(tv) + " 中心）");
        }
        // v0.4.9 占位 TextView：本身不可点、可点父容器才跳转（淘宝搜索入口）。
        // 先沿父链找可点祖先 performClick，再退到触摸分发。
        View clickable = v;
        for (int depth = 0; clickable != null && depth < 6; depth++) {
            if (clickable.isClickable() || clickable.hasOnClickListeners()) break;
            android.view.ViewParent p = clickable.getParent();
            clickable = p instanceof View ? (View) p : null;
        }
        if (clickable != null) {
            clickable.requestFocus();
            if (clickable.performClick()) {
                return "已点击 " + describeView(clickable)
                        + (clickable == v ? "" : "（目标 " + describeView(v) + " 的可点祖先）");
            }
        }
        // performClick 无监听时分发触摸事件到控件中心。
        // v0.4.9 坐标修：getLocationOnScreen 含状态栏偏移，dispatchTouchEvent
        // 用 decorView 本地坐标，旧版直接用屏幕坐标会偏一个状态栏高度、
        // 点偏搜索栏这类小控件。换算到 decor 本地坐标再分发。
        View decor = v.getRootView();
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        int[] decorLoc = new int[2];
        decor.getLocationOnScreen(decorLoc);
        float x = loc[0] - decorLoc[0] + v.getWidth() / 2f;
        float y = loc[1] - decorLoc[1] + v.getHeight() / 2f;
        dispatchTap(decor, x, y);
        return "已分发触摸点击 " + describeView(v);
    }

    private static String input(Map<String, Object> req) {
        Activity act = currentActivity();
        if (act == null) return "失败：当前进程无 Activity";
        String text = Json.str(req, "text", "");
        View v = resolveTarget(req, act);
        if (v == null) {
            View focused = act.getCurrentFocus();
            if (focused instanceof EditText) v = focused;
        }
        if (v instanceof EditText) {
            EditText et = (EditText) v;
            et.requestFocus();
            et.setText(text);
            et.setSelection(et.getText().length());
            return "已输入到 " + describeView(v) + "：" + Node.clip(text, 60);
        }
        if (v instanceof TextView) {
            // v0.4.13 伪输入框（淘宝 searchEdit 等 id 含 edit/search 的
            // TextView）：聚焦 + setText + ACTION_MULTIPLE 按键事件，
            // 让 App 的 TextWatcher/按键处理收到输入。
            String entry = "";
            try { entry = v.getResources().getResourceEntryName(v.getId()); }
            catch (Throwable ignored) {}
            String low = entry.toLowerCase();
            if (low.contains("edit") || low.contains("search")) {
                TextView tv = (TextView) v;
                tv.requestFocus();
                tv.setText(text);
                try {
                    tv.dispatchKeyEvent(new android.view.KeyEvent(
                            android.os.SystemClock.uptimeMillis(), text, 0, 0));
                } catch (Throwable ignored) {}
                return "已输入到伪输入框 " + describeView(v) + "：" + Node.clip(text, 60);
            }
            return "失败：目标控件不是可输入框（" + describeView(v) + "）";
        }
        return "失败：找不到可输入控件";
    }

    private static String swipe(Map<String, Object> req) {
        Activity act = currentActivity();
        if (act == null) return "失败：当前进程无 Activity";
        String dir = Json.str(req, "direction", "up");
        View decor = act.getWindow().getDecorView();
        int w = decor.getWidth(), h = decor.getHeight();
        float x1 = w / 2f, y1 = h / 2f, x2 = x1, y2 = y1;
        switch (dir) {
            case "up": y1 = h * 0.75f; y2 = h * 0.3f; break;
            case "down": y1 = h * 0.3f; y2 = h * 0.75f; break;
            case "left": x1 = w * 0.8f; x2 = w * 0.2f; break;
            case "right": x1 = w * 0.2f; x2 = w * 0.8f; break;
            default: return "失败：未知滑动方向 " + dir;
        }
        long now = android.os.SystemClock.uptimeMillis();
        decor.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x1, y1, 0));
        int steps = 10;
        for (int i = 1; i <= steps; i++) {
            float x = x1 + (x2 - x1) * i / steps;
            float y = y1 + (y2 - y1) * i / steps;
            decor.dispatchTouchEvent(MotionEvent.obtain(now, now + i * 30L, MotionEvent.ACTION_MOVE, x, y, 0));
        }
        decor.dispatchTouchEvent(MotionEvent.obtain(now, now + steps * 30L + 30, MotionEvent.ACTION_UP, x2, y2, 0));
        return "已滑动 " + dir;
    }

    /** 按键（v0.4.8 搜索回车提交）：优先当前焦点 EditText 的 editor action，其次 decorView 分发 KeyEvent。 */
    private static String key(Map<String, Object> req) {
        Activity act = currentActivity();
        if (act == null) return "失败：当前进程无 Activity";
        // v0.4.9 key 字段修：key/keyName 显式字段优先，text 兜底，
        // 都缺才默认 enter（旧版只读 text，{"key":"back"} 变 enter）。
        String k = Json.str(req, "key", Json.str(req, "keyName",
                Json.str(req, "text", "enter"))).trim().toLowerCase();
        if (k.isEmpty()) k = "enter";
        if ("back".equals(k)) { act.onBackPressed(); return "已按键 back"; }
        int keyCode = android.view.KeyEvent.KEYCODE_ENTER;
        int imeAction = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH;
        if ("done".equals(k)) imeAction = android.view.inputmethod.EditorInfo.IME_ACTION_DONE;
        View focused = act.getCurrentFocus();
        if (focused instanceof EditText) {
            EditText et = (EditText) focused;
            et.onEditorAction(imeAction);
            long now = android.os.SystemClock.uptimeMillis();
            et.dispatchKeyEvent(new android.view.KeyEvent(now, now,
                    android.view.KeyEvent.ACTION_DOWN, keyCode, 0));
            et.dispatchKeyEvent(new android.view.KeyEvent(now, now + 50,
                    android.view.KeyEvent.ACTION_UP, keyCode, 0));
            return "已按键 " + k + "（editorAction+回车事件，焦点 " + describeView(et) + "）";
        }
        View decor = act.getWindow().getDecorView();
        long now = android.os.SystemClock.uptimeMillis();
        decor.dispatchKeyEvent(new android.view.KeyEvent(now, now,
                android.view.KeyEvent.ACTION_DOWN, keyCode, 0));
        decor.dispatchKeyEvent(new android.view.KeyEvent(now, now + 50,
                android.view.KeyEvent.ACTION_UP, keyCode, 0));
        return "已按键 " + k + "（无输入焦点，分发到 decorView）";
    }

    private static String back() {
        Activity act = currentActivity();
        if (act == null) return "失败：当前进程无 Activity";
        act.onBackPressed();
        return "已返回";
    }

    private static void dispatchTap(View decor, float x, float y) {
        long now = android.os.SystemClock.uptimeMillis();
        decor.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0));
        decor.dispatchTouchEvent(MotionEvent.obtain(now, now + 80, MotionEvent.ACTION_UP, x, y, 0));
    }

    private static String describeView(View v) {
        StringBuilder sb = new StringBuilder(v.getClass().getSimpleName());
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && t.length() > 0) sb.append(" \"").append(Node.clip(t.toString(), 40)).append('"');
        }
        return sb.toString();
    }

    /** 在 guest 上下文发广播：虚拟 AMS 钩子拦截，显式组件可达未导出 Receiver（待真机验证）。 */
    private static String broadcast(Map<String, Object> req) {
        Context ctx = guestContext();
        Intent i = new Intent();
        String action = Json.str(req, "text", "");
        if (!action.isEmpty()) i.setAction(action);
        String comp = Json.str(req, "component", "");
        if (!comp.isEmpty() && comp.contains("/")) {
            String[] parts = comp.split("/", 2);
            String cls = parts[1].startsWith(".") ? parts[0] + parts[1] : parts[1];
            i.setComponent(new ComponentName(parts[0], cls));
        }
        Object extras = req.get("values");
        if (extras instanceof Map) {
            for (Map.Entry<String, Object> e : Json.castMap(extras).entrySet()) {
                i.putExtra(e.getKey(), String.valueOf(e.getValue()));
            }
        }
        ctx.sendBroadcast(i);
        return "已发送广播 " + (comp.isEmpty() ? action : comp);
    }

    /** 在 guest 上下文调用 Provider：虚拟 PMS 解析 authority，query/insert/update/delete/call。 */
    private static String provider(Map<String, Object> req) throws Exception {
        Context ctx = guestContext();
        String op = Json.str(req, "op", "query");
        Uri uri = Uri.parse(Json.str(req, "uri", ""));
        String where = Json.str(req, "where", "");
        ContentValues values = new ContentValues();
        Object vals = req.get("values");
        if (vals instanceof Map) {
            for (Map.Entry<String, Object> e : Json.castMap(vals).entrySet()) {
                values.put(e.getKey(), String.valueOf(e.getValue()));
            }
        }
        switch (op) {
            case "query": {
                StringBuilder sb = new StringBuilder();
                try (Cursor c = ctx.getContentResolver().query(uri, null, where.isEmpty() ? null : where, null, null)) {
                    if (c == null) return "失败：Provider 无返回（authority 未解析或未导出）";
                    sb.append("共 ").append(c.getCount()).append(" 行，列：");
                    String[] cols = c.getColumnNames();
                    for (String col : cols) sb.append(col).append(' ');
                    int rows = 0;
                    while (c.moveToNext() && rows < 20) {
                        sb.append('\n');
                        for (int i = 0; i < cols.length; i++) {
                            String v;
                            try { v = c.getString(i); } catch (Throwable e) { v = "(blob)"; }
                            sb.append(cols[i]).append('=').append(Node.clip(v, 80)).append(' ');
                        }
                        rows++;
                    }
                }
                return sb.toString();
            }
            case "insert": {
                Uri r = ctx.getContentResolver().insert(uri, values);
                return "已插入，返回 " + r;
            }
            case "update": {
                int n = ctx.getContentResolver().update(uri, values, where.isEmpty() ? null : where, null);
                return "已更新 " + n + " 行";
            }
            case "delete": {
                int n = ctx.getContentResolver().delete(uri, where.isEmpty() ? null : where, null);
                return "已删除 " + n + " 行";
            }
            case "call": {
                Bundle extras = new Bundle();
                for (String k : values.keySet()) extras.putString(k, values.getAsString(k));
                Bundle r = ctx.getContentResolver().call(uri, Json.str(req, "text", "call"), null, extras);
                return "已调用，返回 " + (r == null ? "null" : r.keySet().toString());
            }
            default:
                return "失败：未知 provider op " + op;
        }
    }

    private static Context guestContext() {
        Activity act = currentActivity();
        if (act != null) return act;
        try {
            Class<?> bat = Class.forName("top.niunaijun.blackbox.app.BActivityThread");
            Object app = bat.getMethod("getApplication").invoke(null);
            if (app instanceof Context) return (Context) app;
        } catch (Throwable ignored) {}
        return appCtx;
    }

    // 供宿主侧复用：命令请求构造
    public static Map<String, Object> request(String cmd) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("cmd", cmd);
        return m;
    }

    public static List<String> unused() { return new ArrayList<>(); }
    static Method unusedMethod() { return null; }
}
