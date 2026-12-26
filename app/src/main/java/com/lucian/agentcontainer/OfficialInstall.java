package com.lucian.agentcontainer;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import com.lucian.agentcontainer.agent.GuestBridge;
import com.lucian.agentcontainer.harness.BrowserProvision;
import com.lucian.agentcontainer.harness.BrowserSkill;
import com.lucian.agentcontainer.harness.HarnessTools;
import com.lucian.agentcontainer.harness.WebTools;
import java.io.File;
import java.util.List;

/**
 * Agent 调 Chrome 无 Chrome 时先告知再自动装；经 Chrome 搜官方 APK
 * 下载装入容器（v0.4.17）。只官方域名、校验包名/签名、危险确认、
 * 不绕登录/验证码/风控。告知经 AppLog + 结果首行 + 步骤监听同步给用户。
 */
public final class OfficialInstall {
    private OfficialInstall() {}

    public static final class ChromeResult {
        public String pkg;
        public String notice = "";
        public String error = "";
    }

    /** 确保容器有 Chrome：已有直接用；宿主有先告知再自动克隆；宿主无告知后走官方下载。 */
    public static ChromeResult ensureChrome(HarnessTools.Env env) {
        ChromeResult r = new ChromeResult();
        List<String> container = GuestApps.knownPackages(env.ctx);
        List<String> host = GuestApps.hostPackages(env.ctx);
        BrowserProvision.State st = BrowserProvision.decide(container, host);
        if (st == BrowserProvision.State.IN_CONTAINER) {
            r.pkg = BrowserSkill.pickBrowser(container);
            return r;
        }
        String hostPkg = BrowserProvision.hostBrowserPkg(host);
        r.notice = BrowserProvision.notice(st, hostPkg);
        AppLog.log("[ChromeProvision] " + r.notice);
        if (env.steps != null) env.steps.onStart("chrome_provision", r.notice);
        if (st == BrowserProvision.State.HOST_CLONE) {
            try {
                ApplicationInfo ai = env.ctx.getPackageManager()
                        .getApplicationInfo(hostPkg, 0);
                String res = GuestApps.installCloneRef(env.ctx, ai);
                AppLog.log("[ChromeProvision] 自动克隆 " + hostPkg + " -> " + res);
                if (!res.startsWith("克隆完成") && !res.startsWith("装入完成")) {
                    r.error = r.notice + "\n失败：自动克隆 Chrome 未成功：" + res
                            + "。可手动菜单「装入应用→克隆手机已装应用」勾选 Chrome。";
                    return r;
                }
                r.pkg = hostPkg;
                r.notice += "\n已自动装好 Chrome（克隆引用 " + hostPkg + "）："
                        + res + "\n";
                return r;
            } catch (Exception e) {
                r.error = r.notice + "\n失败：自动克隆 Chrome 异常：" + e.getMessage()
                        + "。可手动菜单克隆 Chrome。";
                return r;
            }
        }
        // 宿主也无 Chrome：官方下载装入（校验+确认），失败如实停下
        String res = installKnownApp(env, "Chrome", true);
        if (res.contains("装入完成") || res.contains("已在容器")) {
            r.pkg = BrowserSkill.pickBrowser(GuestApps.knownPackages(env.ctx));
            r.notice += "\n" + res + "\n";
            if (r.pkg == null) r.error = r.notice + "\n失败：装入后容器仍无 Chrome。";
            return r;
        }
        r.error = r.notice + "\n" + res;
        return r;
    }

    /**
     * 经 Chrome 搜索某 App 官方 APK 并下载装入容器。
     * skipChromeSearch=true 时（装 Chrome 本身）走宿主侧官方页抓取，不冒充经 Chrome 搜。
     */
    public static String installKnownApp(HarnessTools.Env env, String query,
                                         boolean skipChromeSearch) {
        BrowserProvision.KnownApp app = BrowserProvision.findKnown(query);
        if (app == null) {
            StringBuilder names = new StringBuilder();
            for (BrowserProvision.KnownApp a : BrowserProvision.KNOWN)
                names.append(a.name).append("（").append(a.pkg).append("） ");
            return "失败：只自动装入已注册官方来源的应用（" + names
                    + "）。「" + query + "」无官方域名注册表，拒绝从未知来源下载；"
                    + "可手动从官方渠道下载 APK 后用菜单装入。";
        }
        if (GuestApps.knownPackages(env.ctx).contains(app.pkg)) {
            return app.name + "（" + app.pkg + "）已在容器，未重复下载装入。";
        }
        StringBuilder log = new StringBuilder();
        String apkUrl = null;
        try {
            if (!skipChromeSearch) {
                ChromeResult cr = ensureChrome(env);
                if (cr.pkg == null) return cr.error;
                if (!cr.notice.isEmpty()) log.append(cr.notice);
                env.targetPkg = cr.pkg;
                GuestBridge bridge = new GuestBridge(env.ctx, cr.pkg);
                String search = bridge.execute(com.lucian.agentcontainer.agent.Action.parse(
                        "{\"action\":\"web_search\",\"text\":\"" + app.name
                                + " 官方下载 Android APK\",\"engine\":\"bing\"}"));
                log.append("经 Chrome 搜索「").append(app.name)
                   .append(" 官方下载 Android APK」：").append(clip(search, 500)).append("\n");
                // 提取搜索结果链接（宿主公开抓取并标注），挑官方页
                String extract = bridge.execute(com.lucian.agentcontainer.agent.Action.parse(
                        "{\"action\":\"extract\",\"uri\":\""
                                + BrowserSkill.searchUrl(app.name + " 官方下载 Android APK", "bing")
                                + "\"}"));
                log.append("搜索结果提取（公开抓取）：").append(clip(extract, 800)).append("\n");
                // 在 Chrome 里打开官方下载页（搜索命中的官方页优先，注册表官方页兜底）
                String open = bridge.execute(com.lucian.agentcontainer.agent.Action.parse(
                        "{\"action\":\"open_url\",\"uri\":\"" + app.officialPage + "\"}"));
                log.append("Chrome 打开官方页 ").append(app.officialPage)
                   .append("：").append(clip(open, 500)).append("\n");
            } else {
                log.append("宿主与容器均无 Chrome，先经官方页查找 Chrome APK"
                        + "（不冒充经 Chrome 搜索）。\n");
            }
            // 官方页抓取找 APK 直链
            String html = WebTools.fetchRaw(app.officialPage);
            BrowserSkill.Extract ex = BrowserSkill.extractHtml(html, app.officialPage);
            apkUrl = BrowserProvision.pickOfficialApkLink(
                    BrowserProvision.hrefsOf(ex), app, hostAbi());
            log.append("官方页 ").append(app.officialPage).append(" 标题「")
               .append(ex.title).append("」链接 ").append(ex.links.size())
               .append(" 条，官方 APK 直链：")
               .append(apkUrl == null ? "未找到" : apkUrl).append("\n");
            if (apkUrl == null) {
                // 二跳：跟随官方域页面链接（如下载页）再找直链，只跟官方域
                java.util.Set<String> tried = new java.util.HashSet<>();
                tried.add(app.officialPage);
                for (String href : BrowserProvision.hrefsOf(ex)) {
                    if (apkUrl != null) break;
                    if (!BrowserProvision.isOfficialUrl(href, app)) continue;
                    if (href.toLowerCase().contains(".apk")) continue;
                    String page = href.split("#")[0];
                    if (!tried.add(page)) continue;
                    if (tried.size() > 4) break;
                    try {
                        String h2 = WebTools.fetchRaw(page);
                        BrowserSkill.Extract e2 = BrowserSkill.extractHtml(h2, page);
                        apkUrl = BrowserProvision.pickOfficialApkLink(
                                BrowserProvision.hrefsOf(e2), app, hostAbi());
                        log.append("二跳官方页 ").append(page).append(" 链接 ")
                           .append(e2.links.size()).append(" 条，直链：")
                           .append(apkUrl == null ? "未找到" : apkUrl).append("\n");
                    } catch (Exception e) {
                        log.append("二跳官方页 ").append(page).append(" 抓取失败：")
                           .append(e.getMessage()).append("\n");
                    }
                }
            }
            if (apkUrl == null && "org.fdroid.fdroid".equals(app.pkg)) {
                apkUrl = "https://f-droid.org/F-Droid.apk";
                log.append("使用 F-Droid 官方 APK 端点 ").append(apkUrl).append("\n");
            }
            if (apkUrl == null && "org.telegram.messenger".equals(app.pkg)) {
                apkUrl = "https://telegram.org/dl/android/apk";
                log.append("使用 Telegram 官方 APK 端点 ").append(apkUrl).append("\n");
            }
            if (apkUrl == null) {
                return log + "失败：官方页未找到 APK 直链（可能需 Play 商店/JS 渲染）。"
                        + "不改用第三方镜像；请从官方渠道（" + app.officialPage
                        + "）手动下载后菜单装入。"
                        + ("com.android.chrome".equals(app.pkg)
                            ? "Chrome 单 APK 还依赖 TrichromeLibrary 共享库，"
                              + "建议宿主 Play 安装 Chrome 后再克隆引用。" : "");
            }
            File dst = new File(env.ctx.getCacheDir(),
                    "official-" + app.pkg + ".apk");
            final String officialApkUrl = apkUrl;
            WebTools.DownloadResult dl = WebTools.downloadOfficial(apkUrl, dst,
                    host -> BrowserProvision.isOfficialHost(host, app),
                    finalUrl -> BrowserProvision.isMirrorRedirect(
                            officialApkUrl, finalUrl, app));
            log.append("已下载官方 APK：").append(dl.finalUrl).append("，")
               .append(dl.size).append(" B")
               .append(dl.finalUrl.equals(apkUrl) ? "" : "（官方镜像重定向，首跳官方直链 "
                       + apkUrl + "）").append("\n");
            PackageInfo pi = env.ctx.getPackageManager()
                    .getPackageArchiveInfo(dst.getAbsolutePath(), 0);
            String actualPkg = pi == null ? "" : pi.packageName;
            String signer = GuestApps.signerSha256Archive(env.ctx, dst);
            String expected = GuestApps.signerSha256Host(env.ctx, app.pkg);
            // 校验门以首跳官方直链为准；镜像最终 URL 已过同文件名判定并随确认展示
            BrowserProvision.Verdict v = BrowserProvision.verify(app, apkUrl,
                    actualPkg, signer, expected, dl.size);
            String sha = GuestApps.fileSha256(dst);
            log.append("校验：包名 ").append(actualPkg)
               .append(" 版本 ").append(pi == null ? "?" : pi.versionName)
               .append(" 文件SHA-256 ").append(sha)
               .append(" 签名SHA-256 ").append(signer)
               .append(expected.isEmpty() ? "（宿主无同包可比对，指纹随确认展示）"
                                          : "（与宿主同包一致）")
               .append(" -> ").append(v.reason).append("\n");
            if (!v.ok) {
                dst.delete();
                return log + "失败：" + v.reason + "。已删除下载文件，未装入。";
            }
            String detail = "Agent 将把官方 APK 装入容器：\n应用：" + app.name
                    + "（" + actualPkg + " v" + (pi == null ? "?" : pi.versionName) + "）"
                    + "\n来源：" + dl.finalUrl
                    + (dl.finalUrl.equals(apkUrl) ? "" : "\n官方直链（镜像重定向首跳）：" + apkUrl)
                    + "\n大小：" + dl.size + " B"
                    + "\n文件 SHA-256：" + sha
                    + "\n签名 SHA-256：" + signer
                    + "\n官方来源校验：通过（" + String.join("/", app.officialHosts) + "）";
            // 确认弹窗在 Agent 页：先把 Agent 页拉到前台，避免被 guest 挡住超时
            try {
                android.content.Intent front = new android.content.Intent(
                        env.ctx, AgentActivity.class);
                front.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                        | android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                env.ctx.startActivity(front);
                Thread.sleep(1500);
            } catch (Exception ignored) {}
            if (!env.confirmDanger(detail)) {
                dst.delete();
                return log + "用户拒绝装入，未装入，已删除下载文件。";
            }
            String res = GuestApps.installApkFile(env.ctx, dst);
            log.append("装入结果：").append(res).append("\n");
            boolean present = GuestApps.knownPackages(env.ctx).contains(app.pkg);
            return log + (present && res.startsWith("装入完成")
                    ? "装入完成：" + app.name + " 已在容器（" + app.pkg + "）。"
                    : "失败：装入后容器未确认含 " + app.pkg + "：" + res);
        } catch (Exception e) {
            AppLog.log("[OfficialInstall] " + app.name + " 失败：" + e.getMessage());
            return log + "失败：" + e.getMessage();
        }
    }

    private static String hostAbi() {
        String[] abis = android.os.Build.SUPPORTED_ABIS;
        return abis != null && abis.length > 0 ? abis[0] : "";
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        String one = s.replace("\n", " | ");
        return one.length() > max ? one.substring(0, max) + "…" : one;
    }
}
