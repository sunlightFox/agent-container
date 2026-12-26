package com.lucian.agentcontainer.harness;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.List;

/**
 * Agent App 持久化（宿主私有 SQLite，覆盖安装保留）：
 * sessions/messages/tool_calls + memories/skills/schedules/todos/model_profiles/kv。
 */
public final class Store extends SQLiteOpenHelper {
    private static Store instance;
    public static synchronized Store get(Context ctx) {
        if (instance == null) instance = new Store(ctx.getApplicationContext());
        return instance;
    }
    private Store(Context ctx) { super(ctx, "agent_harness.db", null, 1); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE sessions(id INTEGER PRIMARY KEY AUTOINCREMENT,title TEXT,pinned INTEGER DEFAULT 0,target_pkg TEXT DEFAULT '',profile_id INTEGER DEFAULT 0,created_at INTEGER,updated_at INTEGER)");
        db.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY AUTOINCREMENT,session_id INTEGER,role TEXT,content TEXT,created_at INTEGER)");
        db.execSQL("CREATE TABLE tool_calls(id INTEGER PRIMARY KEY AUTOINCREMENT,session_id INTEGER,tool TEXT,args TEXT,result TEXT,status TEXT,created_at INTEGER)");
        db.execSQL("CREATE TABLE memories(id INTEGER PRIMARY KEY AUTOINCREMENT,content TEXT,created_at INTEGER)");
        db.execSQL("CREATE TABLE skills(id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT,prompt TEXT,tools TEXT DEFAULT '',enabled INTEGER DEFAULT 1,builtin INTEGER DEFAULT 0)");
        db.execSQL("CREATE TABLE schedules(id INTEGER PRIMARY KEY AUTOINCREMENT,title TEXT,prompt TEXT,session_id INTEGER,trigger_at INTEGER,repeat_ms INTEGER DEFAULT 0,enabled INTEGER DEFAULT 1,last_result TEXT DEFAULT '')");
        db.execSQL("CREATE TABLE todos(id INTEGER PRIMARY KEY AUTOINCREMENT,session_id INTEGER,text TEXT,done INTEGER DEFAULT 0,created_at INTEGER)");
        db.execSQL("CREATE TABLE model_profiles(id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT,base_url TEXT,model TEXT,key_enc TEXT DEFAULT '',key_encrypted INTEGER DEFAULT 0)");
        db.execSQL("CREATE TABLE kv(k TEXT PRIMARY KEY,v TEXT)");
        seedSkills(db);
    }
    @Override public void onUpgrade(SQLiteDatabase db, int o, int n) {}

    private void seedSkills(SQLiteDatabase db) {
        String[][] seed = {
            {"周报助手", "你帮用户写周报：先问清本周事项（或读工作区文件），输出结构化 Markdown：本周完成/进行中/下周计划/风险。简洁、具体、不编造。", ""},
            {"记账助手", "你帮用户在目标记账 App 里记账：先读控件树确认页面，金额与备注逐项核对，保存前把将要写入的内容汇报用户确认。", "guest"},
            {"调研助手", "你做联网调研：先搜索再抓关键网页，结论附来源链接，区分事实与推测，不编造来源。", "web,file"},
            {"浏览器爬虫", "你用容器内 Chrome 像电脑爬虫一样浏览网页：open_url 打开网址并看页面分类判定（欢迎页自动不登录跳过），extract 提取标题/链接href/正文结构化，链接跳转 open_url 打开 href 不编 URL；web_search 搜索、swipe 滚动、back/forward/reload、tabs 标签、表单先 snapshot 找字段再 input，下载与提交先确认。Chrome 网页内容不在控件树，extract 正文来自公开抓取并标注来源，JS渲染/登录墙/反爬抓不到如实说明，不绕登录/验证码/风控。", "guest,web"},
            {"代码助手", "你写/改代码：先读工作区相关文件，给出可运行代码块并说明，受限脚本只能做沙盒计算、不能跑系统命令。", "file,script"},
        };
        for (String[] s : seed) {
            ContentValues cv = new ContentValues();
            cv.put("name", s[0]); cv.put("prompt", s[1]); cv.put("tools", s[2]);
            cv.put("enabled", 1); cv.put("builtin", 1);
            db.insert("skills", null, cv);
        }
    }

    // ---- sessions ----
    public long createSession(String targetPkg, long profileId) {
        ContentValues cv = new ContentValues();
        long now = System.currentTimeMillis();
        cv.put("title", "新会话"); cv.put("target_pkg", targetPkg == null ? "" : targetPkg);
        cv.put("profile_id", profileId); cv.put("created_at", now); cv.put("updated_at", now);
        return getWritableDatabase().insert("sessions", null, cv);
    }
    public List<SessionLogic.Session> sessions() {
        List<SessionLogic.Session> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("sessions", null, null, null, null, null, "updated_at DESC")) {
            while (c.moveToNext()) {
                SessionLogic.Session s = new SessionLogic.Session();
                s.id = c.getLong(c.getColumnIndexOrThrow("id"));
                s.title = c.getString(c.getColumnIndexOrThrow("title"));
                s.pinned = c.getInt(c.getColumnIndexOrThrow("pinned")) != 0;
                s.targetPkg = c.getString(c.getColumnIndexOrThrow("target_pkg"));
                s.profileId = c.getLong(c.getColumnIndexOrThrow("profile_id"));
                s.updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at"));
                s.preview = lastMessagePreview(s.id);
                out.add(s);
            }
        }
        return SessionLogic.sort(out);
    }
    public SessionLogic.Session session(long id) {
        for (SessionLogic.Session s : sessions()) if (s.id == id) return s;
        return null;
    }
    public void updateSession(long id, String title, Boolean pinned, String targetPkg, Long profileId) {
        ContentValues cv = new ContentValues();
        if (title != null) cv.put("title", title);
        if (pinned != null) cv.put("pinned", pinned ? 1 : 0);
        if (targetPkg != null) cv.put("target_pkg", targetPkg);
        if (profileId != null) cv.put("profile_id", profileId);
        cv.put("updated_at", System.currentTimeMillis());
        getWritableDatabase().update("sessions", cv, "id=?", new String[]{String.valueOf(id)});
    }
    public void touchSession(long id) {
        ContentValues cv = new ContentValues();
        cv.put("updated_at", System.currentTimeMillis());
        getWritableDatabase().update("sessions", cv, "id=?", new String[]{String.valueOf(id)});
    }
    public void deleteSession(long id) {
        SQLiteDatabase db = getWritableDatabase();
        db.delete("messages", "session_id=?", new String[]{String.valueOf(id)});
        db.delete("tool_calls", "session_id=?", new String[]{String.valueOf(id)});
        db.delete("todos", "session_id=?", new String[]{String.valueOf(id)});
        db.delete("sessions", "id=?", new String[]{String.valueOf(id)});
    }

    // ---- messages ----
    public static final class Msg { public long id; public String role; public String content; public long at; }
    public long addMessage(long sessionId, String role, String content) {
        ContentValues cv = new ContentValues();
        cv.put("session_id", sessionId); cv.put("role", role); cv.put("content", content);
        cv.put("created_at", System.currentTimeMillis());
        long id = getWritableDatabase().insert("messages", null, cv);
        touchSession(sessionId);
        return id;
    }
    public List<Msg> messages(long sessionId) {
        List<Msg> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("messages", null, "session_id=?",
                new String[]{String.valueOf(sessionId)}, null, null, "id ASC")) {
            while (c.moveToNext()) {
                Msg m = new Msg();
                m.id = c.getLong(0); m.role = c.getString(2); m.content = c.getString(3); m.at = c.getLong(4);
                out.add(m);
            }
        }
        return out;
    }
    private String lastMessagePreview(long sessionId) {
        try (Cursor c = getReadableDatabase().query("messages", new String[]{"content"}, "session_id=? AND role IN ('user','assistant')",
                new String[]{String.valueOf(sessionId)}, null, null, "id DESC", "1")) {
            if (c.moveToFirst()) {
                String s = c.getString(0).replaceAll("\\s+", " ").trim();
                return s.length() > 40 ? s.substring(0, 40) + "…" : s;
            }
        } catch (Exception ignored) {}
        return "";
    }
    public void addToolCall(long sessionId, String tool, String args, String result, String status) {
        ContentValues cv = new ContentValues();
        cv.put("session_id", sessionId); cv.put("tool", tool); cv.put("args", args);
        cv.put("result", result == null ? "" : (result.length() > 4000 ? result.substring(0, 4000) : result));
        cv.put("status", status); cv.put("created_at", System.currentTimeMillis());
        getWritableDatabase().insert("tool_calls", null, cv);
    }

    public List<String[]> toolCalls(long sessionId) {
        List<String[]> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("tool_calls", null, "session_id=?",
                new String[]{String.valueOf(sessionId)}, null, null, "id ASC")) {
            while (c.moveToNext()) out.add(new String[]{c.getString(2), c.getString(3), c.getString(4), c.getString(5), String.valueOf(c.getLong(6))});
        }
        return out;
    }
    public void clearMemories() { getWritableDatabase().delete("memories", null, null); }

    // ---- memories ----
    public List<String[]> memories() {
        List<String[]> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("memories", null, null, null, null, null, "id ASC")) {
            while (c.moveToNext()) out.add(new String[]{String.valueOf(c.getLong(0)), c.getString(1)});
        }
        return out;
    }
    public long addMemory(String content) {
        ContentValues cv = new ContentValues();
        cv.put("content", content); cv.put("created_at", System.currentTimeMillis());
        return getWritableDatabase().insert("memories", null, cv);
    }
    public void deleteMemory(long id) { getWritableDatabase().delete("memories", "id=?", new String[]{String.valueOf(id)}); }

    // ---- skills ----
    /** v0.4.11：覆盖安装旧 DB 补内置浏览器爬虫 skill（按名去重，只补一次）。 */
    private void ensureBrowserSkill() {
        try {
            SQLiteDatabase db = getWritableDatabase();
            try (Cursor c = db.query("skills", new String[]{"id"}, "name=?",
                    new String[]{"浏览器爬虫"}, null, null, null)) {
                if (c.moveToFirst()) return;
            }
            ContentValues cv = new ContentValues();
            cv.put("name", "浏览器爬虫");
            cv.put("prompt", BrowserSkill.skillPrompt());
            cv.put("tools", "guest,web"); cv.put("enabled", 1); cv.put("builtin", 1);
            db.insert("skills", null, cv);
        } catch (Throwable ignored) {}
    }
    public static final class Skill { public long id; public String name, prompt, tools; public boolean enabled, builtin; }
    public List<Skill> skills() {
        ensureBrowserSkill();
        List<Skill> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("skills", null, null, null, null, null, "id ASC")) {
            while (c.moveToNext()) {
                Skill s = new Skill();
                s.id = c.getLong(0); s.name = c.getString(1); s.prompt = c.getString(2);
                s.tools = c.getString(3); s.enabled = c.getInt(4) != 0; s.builtin = c.getInt(5) != 0;
                out.add(s);
            }
        }
        return out;
    }
    public long saveSkill(long id, String name, String prompt, String tools, boolean enabled) {
        ContentValues cv = new ContentValues();
        cv.put("name", name); cv.put("prompt", prompt); cv.put("tools", tools); cv.put("enabled", enabled ? 1 : 0);
        if (id > 0) { getWritableDatabase().update("skills", cv, "id=?", new String[]{String.valueOf(id)}); return id; }
        return getWritableDatabase().insert("skills", null, cv);
    }
    public void deleteSkill(long id) { getWritableDatabase().delete("skills", "id=? AND builtin=0", new String[]{String.valueOf(id)}); }

    // ---- todos ----
    public static final class Todo { public long id; public String text; public boolean done; }
    public List<Todo> todos(long sessionId) {
        List<Todo> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("todos", null, "session_id=?",
                new String[]{String.valueOf(sessionId)}, null, null, "id ASC")) {
            while (c.moveToNext()) { Todo t = new Todo(); t.id = c.getLong(0); t.text = c.getString(2); t.done = c.getInt(3) != 0; out.add(t); }
        }
        return out;
    }
    public long addTodo(long sessionId, String text) {
        ContentValues cv = new ContentValues();
        cv.put("session_id", sessionId); cv.put("text", text); cv.put("created_at", System.currentTimeMillis());
        return getWritableDatabase().insert("todos", null, cv);
    }
    public void setTodoDone(long id, boolean done) {
        ContentValues cv = new ContentValues(); cv.put("done", done ? 1 : 0);
        getWritableDatabase().update("todos", cv, "id=?", new String[]{String.valueOf(id)});
    }
    public void deleteTodo(long id) { getWritableDatabase().delete("todos", "id=?", new String[]{String.valueOf(id)}); }

    // ---- schedules ----
    public static final class Schedule {
        public long id; public String title, prompt, lastResult; public long sessionId, triggerAt, repeatMs; public boolean enabled;
    }
    public List<Schedule> schedules() {
        List<Schedule> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("schedules", null, null, null, null, null, "trigger_at ASC")) {
            while (c.moveToNext()) {
                Schedule s = new Schedule();
                s.id = c.getLong(0); s.title = c.getString(1); s.prompt = c.getString(2);
                s.sessionId = c.getLong(3); s.triggerAt = c.getLong(4); s.repeatMs = c.getLong(5);
                s.enabled = c.getInt(6) != 0; s.lastResult = c.getString(7);
                out.add(s);
            }
        }
        return out;
    }
    public Schedule schedule(long id) { for (Schedule s : schedules()) if (s.id == id) return s; return null; }
    public long saveSchedule(Schedule s) {
        ContentValues cv = new ContentValues();
        cv.put("title", s.title); cv.put("prompt", s.prompt); cv.put("session_id", s.sessionId);
        cv.put("trigger_at", s.triggerAt); cv.put("repeat_ms", s.repeatMs);
        cv.put("enabled", s.enabled ? 1 : 0); cv.put("last_result", s.lastResult == null ? "" : s.lastResult);
        if (s.id > 0) { getWritableDatabase().update("schedules", cv, "id=?", new String[]{String.valueOf(s.id)}); return s.id; }
        return getWritableDatabase().insert("schedules", null, cv);
    }
    public void deleteSchedule(long id) { getWritableDatabase().delete("schedules", "id=?", new String[]{String.valueOf(id)}); }

    // ---- kv ----
    public String kv(String k, String def) {
        try (Cursor c = getReadableDatabase().query("kv", new String[]{"v"}, "k=?", new String[]{k}, null, null, null)) {
            if (c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignored) {}
        return def;
    }
    public void kvPut(String k, String v) {
        ContentValues cv = new ContentValues(); cv.put("k", k); cv.put("v", v);
        getWritableDatabase().insertWithOnConflict("kv", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }
}
