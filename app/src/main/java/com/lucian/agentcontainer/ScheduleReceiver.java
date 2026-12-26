package com.lucian.agentcontainer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import com.lucian.agentcontainer.harness.Scheduler;
import com.lucian.agentcontainer.harness.Store;

/** 定时任务到点：通知 + 指令写入会话（system 消息标记待执行），重复任务顺延下一次。 */
public class ScheduleReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        long id = intent.getLongExtra("schedule_id", -1);
        Store store = Store.get(ctx);
        Store.Schedule s = store.schedule(id);
        if (s == null || !s.enabled) return;
        AppLog.init(ctx);
        AppLog.log("定时任务到点：" + s.title);
        if (s.sessionId > 0) {
            store.addMessage(s.sessionId, "system", "⏰ 定时任务「" + s.title + "」到点，待执行指令：" + s.prompt);
        }
        store.kvPut("pending_schedule_prompt", s.prompt);
        store.kvPut("pending_schedule_session", String.valueOf(s.sessionId));
        s.lastResult = "已于 " + new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                .format(new java.util.Date()) + " 到点提醒，打开 Agent 自动执行";
        if (s.repeatMs > 0) {
            while (s.triggerAt <= System.currentTimeMillis()) s.triggerAt += s.repeatMs;
            store.saveSchedule(s);
            Scheduler.arm(ctx, s);
        } else {
            s.enabled = false;
            store.saveSchedule(s);
        }
        notifyUser(ctx, s);
    }

    private void notifyUser(Context ctx, Store.Schedule s) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        String channel = "agent_schedule";
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(channel, "Agent 定时任务", NotificationManager.IMPORTANCE_DEFAULT));
        }
        Intent open = new Intent(ctx, AgentActivity.class);
        open.putExtra("session_id", s.sessionId);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(ctx, channel) : new Notification.Builder(ctx);
        b.setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Agent 定时任务：" + s.title)
                .setContentText(s.prompt)
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(ctx, (int) (20000 + s.id), open, flags));
        try { nm.notify((int) (30000 + s.id), b.build()); } catch (Exception ignored) {}
    }
}
