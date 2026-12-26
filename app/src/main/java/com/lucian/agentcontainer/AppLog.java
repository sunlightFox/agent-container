package com.lucian.agentcontainer;

import android.content.Context;
import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 带时间戳的日志：内存环 + 落盘到 filesDir/container.log，可清空。 */
public final class AppLog {
    private static final List<String> LINES = new ArrayList<>();
    private static Context appCtx;
    private AppLog() {}
    public static synchronized void init(Context c) { appCtx = c.getApplicationContext(); }
    public static synchronized void log(String msg) {
        String line = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(new Date()) + "  " + msg;
        LINES.add(line);
        if (LINES.size() > 500) LINES.remove(0);
        if (appCtx != null) {
            try (FileWriter w = new FileWriter(new File(appCtx.getFilesDir(), "container.log"), true)) {
                w.write(line + "\n");
            } catch (Exception ignored) {}
        }
    }
    public static synchronized String dump() {
        StringBuilder sb = new StringBuilder();
        for (String l : LINES) sb.append(l).append('\n');
        return sb.length() == 0 ? "（暂无日志）" : sb.toString();
    }
    public static synchronized void clear() {
        LINES.clear();
        if (appCtx != null) new File(appCtx.getFilesDir(), "container.log").delete();
    }
}
