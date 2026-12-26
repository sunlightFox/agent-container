package com.lucian.agentcontainer.harness;

import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 无 Chrome 三态告知/自动装 + 官方 APK 来源与校验门纯逻辑（v0.4.17）。
 * 只认官方域名；包名不符/签名缺失/非官方来源一律不装。签名指纹：
 * 宿主同包存在时必须一致；预置指纹（核定后填）存在时必须一致；
 * 都没有时指纹随危险确认文案展示给用户决定，不静默装。
 */
public final class BrowserProvision {
    private BrowserProvision() {}

    public enum State { IN_CONTAINER, HOST_CLONE, HOST_MISSING }

    public static State decide(List<String> containerPkgs, List<String> hostPkgs) {
        if (BrowserSkill.pickBrowser(containerPkgs) != null) return State.IN_CONTAINER;
        if (hostPkgs != null) for (String p : BrowserSkill.BROWSER_PKGS)
            if (hostPkgs.contains(p)) return State.HOST_CLONE;
        return State.HOST_MISSING;
    }

    public static String hostBrowserPkg(List<String> hostPkgs) {
        if (hostPkgs != null) for (String p : BrowserSkill.BROWSER_PKGS)
            if (hostPkgs.contains(p)) return p;
        return null;
    }

    public static String notice(State st, String hostPkg) {
        switch (st) {
            case IN_CONTAINER: return "";
            case HOST_CLONE:
                return "告知：容器内没有 Chrome，手机宿主已装 " + hostPkg
                        + "。我将自动克隆引用进容器（不复制 APK、不动宿主数据），"
                        + "装好后继续刚才的任务。";
            default:
                return "告知：容器与手机宿主都没有 Chrome。我将只从 Google 官方来源"
                        + "查找 Chrome APK，校验包名与签名并经你确认后装入；"
                        + "找不到官方包时停下说明，不用第三方镜像。";
        }
    }

    /** 已知官方应用注册表：名称别名/包名/官方域名/官方下载页。 */
    public static final class KnownApp {
        public final String name;
        public final String[] aliases;
        public final String pkg;
        public final String[] officialHosts;
        public final String officialPage;
        KnownApp(String name, String[] aliases, String pkg, String[] hosts, String page) {
            this.name = name; this.aliases = aliases; this.pkg = pkg;
            this.officialHosts = hosts; this.officialPage = page;
        }
    }

    public static final List<KnownApp> KNOWN = Arrays.asList(
            new KnownApp("微信", new String[]{"微信", "wechat", "weixin"}, "com.tencent.mm",
                    new String[]{"weixin.qq.com", "dldir1.qq.com", "dldir1v6.qq.com",
                            "wx.qq.com", "res.wx.qq.com"},
                    "https://weixin.qq.com/"),
            new KnownApp("Chrome", new String[]{"chrome", "谷歌浏览器", "google chrome"},
                    "com.android.chrome",
                    new String[]{"google.com", "dl.google.com", "play.google.com",
                            "chrome.com", "android.com"},
                    "https://www.google.com/chrome/"),
            new KnownApp("Telegram", new String[]{"telegram", "电报"}, "org.telegram.messenger",
                    new String[]{"telegram.org", "t.me"},
                    "https://telegram.org/android"),
            new KnownApp("Firefox", new String[]{"firefox", "火狐"}, "org.mozilla.firefox",
                    new String[]{"mozilla.org", "download.mozilla.org", "ftp.mozilla.org"},
                    "https://www.mozilla.org/firefox/mobile/"),
            new KnownApp("Signal", new String[]{"signal"}, "org.thoughtcrime.securesms",
                    new String[]{"signal.org", "updates.signal.org"},
                    "https://signal.org/android/apk/"),
            new KnownApp("F-Droid", new String[]{"f-droid", "fdroid"}, "org.fdroid.fdroid",
                    new String[]{"f-droid.org"},
                    "https://f-droid.org/"),
            new KnownApp("VLC", new String[]{"vlc", "VLC播放器"}, "org.videolan.vlc",
                    new String[]{"videolan.org", "get.videolan.org"},
                    "https://get.videolan.org/vlc-android/last/"),
            new KnownApp("钉钉", new String[]{"钉钉", "dingtalk"}, "com.alibaba.android.rimet",
                    new String[]{"dingtalk.com", "alicdn.com"},
                    "https://www.dingtalk.com/download")
    );

    public static KnownApp findKnown(String query) {
        if (query == null) return null;
        String q = query.trim().toLowerCase();
        for (KnownApp a : KNOWN) {
            if (a.pkg.equalsIgnoreCase(q)) return a;
            for (String al : a.aliases) if (al.equalsIgnoreCase(q)) return a;
        }
        return null;
    }

    public static String hostOf(String url) {
        try { return new URL(url).getHost().toLowerCase(); }
        catch (Exception e) { return ""; }
    }

    public static boolean isOfficialHost(String host, KnownApp app) {
        if (host == null || app == null) return false;
        String h = host.toLowerCase();
        for (String o : app.officialHosts)
            if (h.equals(o) || h.endsWith("." + o)) return true;
        return false;
    }

    public static boolean isOfficialUrl(String url, KnownApp app) {
        return url != null && url.toLowerCase().startsWith("https://")
                && isOfficialHost(hostOf(url), app);
    }

    /** 从链接列表挑官方 APK 直链（href 含 .apk 且官方域名）；无则 null。 */
    public static String pickOfficialApkLink(List<String> hrefs, KnownApp app) {
        if (hrefs == null) return null;
        for (String h : hrefs) {
            if (h == null) continue;
            String low = h.toLowerCase();
            if ((low.contains(".apk") ) && isOfficialUrl(h, app)) return h;
        }
        return null;
    }

    /** ABI 优选：官方目录常并列多 ABI 包，优先宿主 ABI，其次无 ABI 标记的通用包，
     *  再次任意官方包（装入校验/ABI 警告兜底）。preferredAbi 可空。 */
    public static String pickOfficialApkLink(List<String> hrefs, KnownApp app,
                                             String preferredAbi) {
        if (hrefs == null) return null;
        String generic = null, any = null;
        String[] abiTags = {"arm64-v8a", "armeabi-v7a", "x86_64", "x86"};
        for (String h : hrefs) {
            if (h == null || !h.toLowerCase().contains(".apk")
                    || !isOfficialUrl(h, app)) continue;
            String low = h.toLowerCase();
            if (preferredAbi != null && !preferredAbi.isEmpty()
                    && low.contains(preferredAbi.toLowerCase())) return h;
            boolean tagged = false;
            for (String t : abiTags) if (low.contains(t)) { tagged = true; break; }
            if (!tagged && generic == null) generic = h;
            if (any == null) any = h;
        }
        return generic != null ? generic : any;
    }

    /** 从搜索结果链接挑官方页面（非 APK 的官方域链接）；无则 null。 */
    public static String pickOfficialPageLink(List<String> hrefs, KnownApp app) {
        if (hrefs == null) return null;
        for (String h : hrefs) if (isOfficialUrl(h, app)) return h;
        return null;
    }

    public static final class Verdict {
        public final boolean ok;
        public final String reason;
        Verdict(boolean ok, String r) { this.ok = ok; reason = r; }
    }

    /**
     * 装入前校验门。expectedSigner 为宿主同包/预置指纹（可空）；
     * signer 为下载包实际指纹。任一硬门不过 ok=false 且不得装入。
     */
    public static Verdict verify(KnownApp app, String finalUrl, String actualPkg,
                                 String signerSha256, String expectedSigner,
                                 long sizeBytes) {
        if (app == null) return new Verdict(false, "未知应用，无官方来源注册表，拒绝自动装入");
        if (!isOfficialUrl(finalUrl, app))
            return new Verdict(false, "下载来源非官方域名（" + hostOf(finalUrl)
                    + "），拒绝装入；只认 " + String.join("/", app.officialHosts));
        if (!app.pkg.equals(actualPkg))
            return new Verdict(false, "包名不符：期望 " + app.pkg + "，实际 " + actualPkg
                    + "，拒绝装入");
        if (signerSha256 == null || signerSha256.isEmpty())
            return new Verdict(false, "APK 无签名证书信息，拒绝装入");
        if (expectedSigner != null && !expectedSigner.isEmpty()
                && !expectedSigner.equalsIgnoreCase(signerSha256))
            return new Verdict(false, "签名指纹与宿主同包/预置指纹不一致，拒绝装入");
        if (sizeBytes <= 0) return new Verdict(false, "下载文件为空，拒绝装入");
        if (sizeBytes > 600L * 1024 * 1024)
            return new Verdict(false, "下载文件异常过大（" + sizeBytes + " B），拒绝装入");
        return new Verdict(true, "官方来源+包名+签名校验通过");
    }

    /** 官方镜像重定向判定：首跳官方 URL 经 https 重定向到镜像站时，
     *  仅当文件名与官方直链完全一致才放行（VideoLAN 等官方镜像分发机制）。
     *  包名/签名/危险确认门不变，镜像域名与最终 URL 随确认展示。 */
    public static boolean isMirrorRedirect(String officialUrl, String finalUrl,
                                           KnownApp app) {
        if (!isOfficialUrl(officialUrl, app)) return false;
        if (finalUrl == null || !finalUrl.toLowerCase().startsWith("https://"))
            return false;
        String a = officialUrl.split("[?#]")[0];
        String b = finalUrl.split("[?#]")[0];
        String fa = a.substring(a.lastIndexOf('/') + 1);
        String fb = b.substring(b.lastIndexOf('/') + 1);
        return !fa.isEmpty() && fa.equals(fb) && fa.toLowerCase().endsWith(".apk");
    }

    public static List<String> hrefsOf(BrowserSkill.Extract ex) {
        List<String> out = new ArrayList<>();
        if (ex != null) for (BrowserSkill.Link l : ex.links) out.add(l.href);
        return out;
    }
}
