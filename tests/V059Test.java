import com.lucian.agentcontainer.harness.BrowserProvision;
import com.lucian.agentcontainer.harness.BrowserSkill;
import com.lucian.agentcontainer.harness.DesignTokens;
import java.util.Arrays;
import java.util.List;

/** v059: Chrome FRE skip / VLC official ABI pick / Figma24-30 tokens. */
public class V059Test {
    static int pass = 0, fail = 0;
    static void ok(boolean c, String n) {
        if (c) pass++; else { fail++; System.out.println("FAIL " + n); }
    }
    public static void main(String[] args) {
        // Chrome FRE
        ok(BrowserSkill.SKIP_FRE_EXTRA.equals("skip_first_run_experience"), "skip fre extra name");
        ok(BrowserSkill.isChromeFamily("com.android.chrome"), "chrome family");
        ok(BrowserSkill.isChromeFamily("com.chrome.beta"), "chrome beta family");
        ok(!BrowserSkill.isChromeFamily("org.mozilla.firefox"), "firefox not chrome");
        ok(!BrowserSkill.isChromeFamily(null), "null not chrome");
        ok(BrowserSkill.DOWNLOAD_CONFIRM_TEXTS[0].equals("Download anyway"), "download keep first");
        ok(Arrays.asList(BrowserSkill.DOWNLOAD_CONFIRM_TEXTS).contains("Download"), "download dialog btn");

        // VLC official + ABI pick
        BrowserProvision.KnownApp vlc = BrowserProvision.findKnown("VLC");
        ok(vlc != null && vlc.pkg.equals("org.videolan.vlc"), "vlc known");
        ok(BrowserProvision.isOfficialUrl("https://get.videolan.org/vlc-android/last/", vlc), "vlc official host");
        ok(!BrowserProvision.isOfficialUrl("https://videolan.org.evil.com/x.apk", vlc), "vlc spoof rejected");
        List<String> hrefs = Arrays.asList(
            "https://get.videolan.org/vlc-android/last/VLC-Android-3.7.1-arm64-v8a.apk",
            "https://get.videolan.org/vlc-android/last/VLC-Android-3.7.1-x86_64.apk",
            "https://get.videolan.org/vlc-android/last/VLC-Android-3.7.1-armeabi-v7a.apk");
        ok(BrowserProvision.pickOfficialApkLink(hrefs, vlc, "x86_64").contains("x86_64"), "abi x86_64 preferred");
        ok(BrowserProvision.pickOfficialApkLink(hrefs, vlc, "arm64-v8a").contains("arm64"), "abi arm64 preferred");
        ok(BrowserProvision.pickOfficialApkLink(
            Arrays.asList("https://get.videolan.org/a-arm64-v8a.apk",
                          "https://get.videolan.org/a.apk"), vlc, "x86_64")
            .equals("https://get.videolan.org/a.apk"), "generic fallback over wrong abi");
        ok(BrowserProvision.pickOfficialApkLink(hrefs, vlc, null) != null, "no abi still picks official");
        ok(BrowserProvision.verify(vlc, hrefs.get(1), "org.videolan.vlc", "abc", "", 1000).ok, "vlc verify ok");
        ok(!BrowserProvision.verify(vlc, hrefs.get(1), "com.evil", "abc", "", 1000).ok, "vlc pkg mismatch rejected");

        // Figma 24-30 tokens/logic
        ok(DesignTokens.HOME_GREETING.equals("有什么可以帮你"), "24 greeting");
        ok(DesignTokens.INPUT_HINT.equals("问 Agent 任何事"), "24 hint");
        ok(DesignTokens.HOME_TITLE >= 26, "24 big title");
        ok(DesignTokens.HOME_SUGGESTIONS.length == 4, "24 suggestion capsules");
        ok(DesignTokens.PLUS_MENU[0].equals("照片") && DesignTokens.PLUS_MENU[1].equals("拍照")
                && DesignTokens.PLUS_MENU[2].equals("文件"), "26 plus menu photo/camera/file");
        ok(DesignTokens.SETTINGS_SECTIONS.length == 6, "29 settings sections");
        ok(DesignTokens.formatTimer(0).equals("00:00"), "28 timer 0");
        ok(DesignTokens.formatTimer(65000).equals("01:05"), "28 timer 65s");
        ok(DesignTokens.formatTimer(-5).equals("00:00"), "28 timer negative");
        ok(DesignTokens.waveformLevel(-2f) >= 0.08f && DesignTokens.waveformLevel(10f) == 1f, "28 waveform clamp");
        ok(DesignTokens.waveformLevel(4f) > DesignTokens.waveformLevel(0f), "28 waveform monotonic");
        ok(DesignTokens.attachmentLabel("a.png", 2048, true).contains("图片"), "27 image label");
        ok(DesignTokens.attachmentLabel("a.pdf", 3 * 1024 * 1024, false).contains("MB"), "27 file label mb");
        ok(DesignTokens.contrast(DesignTokens.INK, DesignTokens.INPUT_BG) >= 4.5, "24 input contrast");
        ok(BrowserSkill.mergeFirstRunPrefs("").contains("first_run_flow"), "prefs seed empty");
        ok(BrowserSkill.mergeFirstRunPrefs("<map><boolean name=\"first_run_flow\" value=\"false\" /></map>")
                .contains("value=\"true\""), "prefs seed flips false");
        ok(BrowserSkill.mergeFirstRunPrefs("<map><string name=\"x\">y</string></map>").contains("x"), "prefs seed keeps others");
        ok(BrowserProvision.isMirrorRedirect(hrefs.get(1),
            "https://free.nchc.org.tw/vlc/vlc-android/3.7.1/VLC-Android-3.7.1-x86_64.apk", vlc), "mirror same filename");
        ok(!BrowserProvision.isMirrorRedirect(hrefs.get(1),
            "https://evil.example/other.apk", vlc), "mirror diff filename rejected");
        ok(!BrowserProvision.isMirrorRedirect("https://evil.example/VLC-Android-3.7.1-x86_64.apk",
            "https://free.nchc.org.tw/VLC-Android-3.7.1-x86_64.apk", vlc), "mirror first hop must official");
        System.out.println("V059Test PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }
}
