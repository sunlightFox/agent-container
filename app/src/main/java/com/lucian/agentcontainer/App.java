package com.lucian.agentcontainer;

import android.app.Application;
import android.content.Context;
import android.util.Log;
import java.io.File;
import com.lucian.agentcontainer.agent.GuestAgentServer;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.configuration.ClientConfiguration;

/** Agent容器宿主 Application：按上游 App/BlackBoxLoader 的初始化顺序接入引擎。 */
public class App extends Application {
    private static Context ctx;
    public static Context getContext() { return ctx; }

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        ctx = base;
        try { BlackBoxCore.get().closeCodeInit(); } catch (Throwable e) { Log.e("AgentContainer", "closeCodeInit", e); }
        try { BlackBoxCore.get().onBeforeMainApplicationAttach(this, base); } catch (Throwable e) { Log.e("AgentContainer", "onBeforeAttach", e); }
        try {
            BlackBoxCore.get().doAttachBaseContext(base, new ClientConfiguration() {
                @Override public String getHostPackageName() { return base.getPackageName(); }
                @Override public boolean isHideRoot() { return false; }
                // v0.4.8 freezer 防护：开启 BlackBox daemon 前台保活服务，
                // 降低容器切后台后 guest stub 进程被 cached app freezer 冻结的概率；
                // 自检见 GuestBridge.keepAliveStatus / 本地命令 /保活。
                @Override public boolean isEnableDaemonService() { return true; }
                @Override public boolean isUseVpnNetwork() { return false; }
                @Override public boolean isDisableFlagSecure() { return false; }
                @Override public boolean requestInstallPackage(File file, int userId) { return false; }
            });
        } catch (Throwable e) { Log.e("AgentContainer", "doAttachBaseContext", e); }
        try { BlackBoxCore.get().onAfterMainApplicationAttach(this, base); } catch (Throwable e) { Log.e("AgentContainer", "onAfterAttach", e); }
        // v0.4.4：attach 阶段就启动进程内 Agent 服务（幂等）。客人 stub 进程的
        // Application 可能被引擎替换为 guest Application，onCreate 不保证以宿主身份跑；
        // attachBaseContext 是每个进程必经之路，保证客人进程尽早注册。
        try { GuestAgentServer.start(base); } catch (Throwable e) { Log.e("AgentContainer", "agentServerAttach", e); }
    }

    @Override public void onCreate() {
        super.onCreate();
        try { BlackBoxCore.get().doCreate(); } catch (Throwable e) { Log.e("AgentContainer", "doCreate", e); }
        // v0.3：每个进程（主进程/客人 stub 进程）都启动进程内 Agent 服务，
        // 宿主 UI 经抽象 socket 读客人进程的控件树并执行动作。
        try { GuestAgentServer.start(this); } catch (Throwable e) { Log.e("AgentContainer", "agentServer", e); }
    }
}
