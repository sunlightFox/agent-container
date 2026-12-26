package com.lucian.agentcontainer.harness;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import com.lucian.agentcontainer.ScheduleReceiver;

/**
 * 定时任务调度（AlarmManager 可行范围）：到点唤起 ScheduleReceiver，
 * 发通知并把指令写入对应会话待执行；App 在前台/进程存活时由 Agent 页自动续跑。
 * 边界：省电策略可能延迟或杀后台，不保证准时常驻；结果回报在任务列表 last_result。
 */
public final class Scheduler {
    private Scheduler() {}

    public static void arm(Context ctx, Store.Schedule s) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = pending(ctx, s.id);
        if (!s.enabled || s.triggerAt <= System.currentTimeMillis()) { am.cancel(pi); return; }
        try {
            if (Build.VERSION.SDK_INT >= 23) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, s.triggerAt, pi);
            else am.setExact(AlarmManager.RTC_WAKEUP, s.triggerAt, pi);
        } catch (Exception e) {
            try { am.set(AlarmManager.RTC_WAKEUP, s.triggerAt, pi); } catch (Exception ignored) {}
        }
    }

    public static void cancel(Context ctx, long id) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(pending(ctx, id));
    }

    public static void armAll(Context ctx) {
        for (Store.Schedule s : Store.get(ctx).schedules()) arm(ctx, s);
    }

    private static PendingIntent pending(Context ctx, long id) {
        Intent i = new Intent(ctx, ScheduleReceiver.class);
        i.putExtra("schedule_id", id);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(ctx, (int) (10000 + id), i, flags);
    }

    /** 解析「30分钟后/2小时后/明天9点/每天9点」类简单时间，返回 [triggerAt, repeatMs]，解析不了返回 null。 */
    public static long[] parseWhen(String text, long now) {
        if (text == null) return null;
        String t = text.replace(" ", "");
        java.util.regex.Matcher m;
        m = java.util.regex.Pattern.compile("(\\d+)分钟后").matcher(t);
        if (m.find()) return new long[]{now + Long.parseLong(m.group(1)) * 60000L, 0};
        m = java.util.regex.Pattern.compile("(\\d+)小时后").matcher(t);
        if (m.find()) return new long[]{now + Long.parseLong(m.group(1)) * 3600000L, 0};
        m = java.util.regex.Pattern.compile("(每天|每日)?(\\d{1,2})[:点](\\d{1,2})?分?").matcher(t);
        if (m.find()) {
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.setTimeInMillis(now);
            c.set(java.util.Calendar.HOUR_OF_DAY, Integer.parseInt(m.group(2)));
            c.set(java.util.Calendar.MINUTE, m.group(3) == null ? 0 : Integer.parseInt(m.group(3)));
            c.set(java.util.Calendar.SECOND, 0);
            if (t.contains("明天")) c.add(java.util.Calendar.DAY_OF_YEAR, 1);
            else if (c.getTimeInMillis() <= now) c.add(java.util.Calendar.DAY_OF_YEAR, 1);
            boolean daily = m.group(1) != null;
            return new long[]{c.getTimeInMillis(), daily ? 86400000L : 0};
        }
        return null;
    }
}
