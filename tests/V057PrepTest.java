import com.lucian.agentcontainer.agent.Node;
import com.lucian.agentcontainer.harness.AppAdapters;
import com.lucian.agentcontainer.harness.CloneNativePlan;
import com.lucian.agentcontainer.harness.SearchPrep;

import java.util.Arrays;
import java.util.LinkedHashSet;

/**
 * v0.4.16 单测：CloneNativePlan/SearchPrep 纯逻辑回归 +
 * v0.4.15 两条 bug 特征化已翻转为已修复断言（findEditable 改调 v2）。
 */
public class V057PrepTest {
    static int passed = 0, failed = 0;
    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static Node node(int idx, String cls, String id, String text, boolean clickable,
                     boolean editable, int[] bounds) {
        Node n = new Node();
        n.index = idx; n.cls = cls; n.id = id; n.text = text;
        n.clickable = clickable; n.editable = editable;
        n.visible = true; n.enabled = true; n.bounds = bounds;
        return n;
    }

    static Node root() {
        return node(0, "FrameLayout", "", "", false, false, new int[]{0, 0, 1080, 2337});
    }

    public static void main(String[] args) {
        // ===== v0.4.15 bug 已修复（原特征化翻转）=====
        Node r1 = root();
        Node pseudo = node(125, "FontScaleTextView", "searchEdit", "今年流行漂亮女装",
                true, false, new int[]{121, 82, 497, 161});
        Node real = node(126, "EditText", "search_input", "", true, true,
                new int[]{121, 82, 800, 161});
        r1.children.add(pseudo); r1.children.add(real);
        check("[已修复] findEditable 真 EditText 优先于伪框",
                AppAdapters.findEditable(r1).index == 126);

        Node r2 = root();
        Node pseudoZero = node(10, "FontScaleTextView", "searchEdit", "热词",
                true, false, new int[]{0, 0, 0, 0});
        r2.children.add(pseudoZero);
        check("[已修复] bounds 全 0 时 findEditable 可识别伪框",
                AppAdapters.findEditable(r2) != null
                        && AppAdapters.findEditable(r2).index == 10);

        // ===== SearchPrep.findEditableV2 =====
        check("v2 真 EditText 优先于伪框",
                SearchPrep.findEditableV2(r1).index == 126);
        check("v2 bounds 全 0 伪框可识别",
                SearchPrep.findEditableV2(r2) != null
                        && SearchPrep.findEditableV2(r2).index == 10);
        Node r3 = root();
        r3.children.add(node(5, "FontScaleTextView", "searchEdit", "热词",
                true, false, new int[]{121, 82, 497, 161}));
        check("v2 只有伪框时返回伪框", SearchPrep.findEditableV2(r3).index == 5);
        Node r4 = root();
        r4.children.add(node(6, "EditText", "password_input", "", true, true,
                new int[]{100, 100, 800, 180}));
        r4.children.add(node(7, "FontScaleTextView", "searchEdit", "热词",
                true, false, new int[]{121, 82, 497, 161}));
        check("v2 密码框不误认、退回伪框", SearchPrep.findEditableV2(r4).index == 7);
        check("v2 空树 null", SearchPrep.findEditableV2(null) == null);

        // 回显 v2：任意 id 含 edit 的按钮不假回显
        Node r5 = root();
        r5.children.add(node(8, "Button", "edit_profile_btn", "手机", true, false,
                new int[]{0, 900, 300, 980}));
        check("v2 edit 按钮不假回显", !SearchPrep.editableContainsV2(r5, "手机"));
        Node r6 = root();
        r6.children.add(node(9, "FontScaleTextView", "searchEdit", "手机",
                true, false, new int[]{121, 82, 497, 161}));
        check("v2 searchEdit 回显成立", SearchPrep.editableContainsV2(r6, "手机"));

        // 提交按钮 v2
        Node r7 = root();
        r7.children.add(node(20, "TextView", "search_entry", "搜索", true, false,
                new int[]{0, 80, 600, 160}));
        r7.children.add(node(21, "Button", "search_btn", "搜索", true, false,
                new int[]{800, 80, 1000, 160}));
        check("v2 提交按钮优先 search_btn 而非入口",
                SearchPrep.findSubmitV2(r7).index == 21);
        Node r8 = root();
        r8.children.add(node(22, "Button", "", "确定", true, false,
                new int[]{0, 900, 300, 980}));
        check("v2 不认通用确定为提交", SearchPrep.findSubmitV2(r8) == null);

        // 结果验证 v2
        Node home = root();
        for (String t : new String[]{"全部", "为你推荐", "价格"}) {
            home.children.add(node(home.children.size() + 1, "TextView", "", t,
                    true, false, new int[]{0, 0, 100, 50}));
        }
        check("v2 回首页特征凑数不误闭环",
                SearchPrep.verifyV2(home, "手机", "WelcomeActivity", "WelcomeActivity").kind
                        == SearchPrep.VerifyKind.HOME_RETURNED);
        Node results = root();
        for (String t : new String[]{"手机", "综合", "销量", "筛选"}) {
            results.children.add(node(results.children.size() + 1, "TextView", "", t,
                    true, false, new int[]{0, 0, 100, 50}));
        }
        check("v2 结果页闭环",
                SearchPrep.verifyV2(results, "手机", "WelcomeActivity", "SearchResultActivity").ok());
        Node still = root();
        still.children.add(node(1, "EditText", "search_input", "手机", true, true,
                new int[]{100, 80, 800, 160}));
        check("v2 只有回显判仍在搜索页",
                SearchPrep.verifyV2(still, "手机", "WelcomeActivity", "SearchActivity").kind
                        == SearchPrep.VerifyKind.STILL_SEARCH);

        Node srp = root();
        srp.children.add(node(1, "TextView", "searchEdit", "手机", true, false,
                new int[]{121, 82, 497, 161}));
        srp.children.add(node(2, "View", "libsf_srp_list_blank", "", false, false,
                new int[]{0, 206, 1080, 207}));
        for (int i = 0; i < 3; i++) {
            srp.children.add(node(10 + i, "M3ListContainer", "", "荣耀手机" + i,
                    true, false, new int[]{0, 207 + i * 400, 1080, 607 + i * 400}));
            Node shop = node(20 + i, "ShopInfoView", "", "", true, false,
                    new int[]{404, 552, 1004, 594});
            shop.desc = "荣耀官方旗舰店 进店";
            srp.children.add(shop);
        }
        check("v2 SRP 结构特征闭环（无筛选 tab 文字）",
                SearchPrep.verifyV2(srp, "手机", "WelcomeActivity",
                        "com.taobao.search.uniform.SearchActivity").ok());

        // 轮询预算
        check("预算 正常继续",
                SearchPrep.pollDecision(1000, 1, 0.1, true, 500)
                        == SearchPrep.PollDecision.CONTINUE);
        check("预算 全局截止停",
                SearchPrep.pollDecision(150_000, 1, 0.1, true, 500)
                        == SearchPrep.PollDecision.STOP_DEADLINE);
        check("预算 阶段上限停",
                SearchPrep.pollDecision(1000, 6, 0.1, true, 500)
                        == SearchPrep.PollDecision.STOP_STAGE_CAP);
        check("预算 bounds 全0 无变化停",
                SearchPrep.pollDecision(1000, 2, 0.95, false, 500)
                        == SearchPrep.PollDecision.STOP_STALE_TREE);
        check("预算 心跳停滞停",
                SearchPrep.pollDecision(1000, 1, 0.1, true, 20_000)
                        == SearchPrep.PollDecision.STOP_STALE_TREE);
        Node sparse = root();
        for (int i = 0; i < 53; i++) {
            sparse.children.add(node(i + 1, "View", "", "", false, false,
                    new int[]{0, 0, 0, 0}));
        }
        check("boundsZeroRatio 稀疏树≈0.98", SearchPrep.boundsZeroRatio(sparse) > 0.9);

        // ===== CloneNativePlan =====
        // Chrome 形态：克隆、单 APK、宿主 primary x86_64、base 有 x86_64 库、
        // 宿主 native 目录空（extractNativeLibs=false）、带 trichrome 共享库
        CloneNativePlan.Input chrome = new CloneNativePlan.Input();
        chrome.cloneRef = true;
        chrome.hostPrimaryCpuAbi = "x86_64";
        chrome.hostSecondaryCpuAbi = "armeabi-v7a";
        chrome.hostNativeLibraryDir = "/data/app/com.android.chrome/lib/x86_64";
        chrome.hostNativeDirReadable = false;
        chrome.hostSharedLibraryFiles = Arrays.asList(
                "/data/app/com.google.android.trichrome/TrichromeLibrary.apk");
        chrome.baseLibAbis = new LinkedHashSet<>(Arrays.asList("x86_64"));
        chrome.supportedAbis = new String[]{"x86_64", "x86"};
        chrome.containerAppLibDir = "/data/user/0/host/blackbox/data/app/com.android.chrome/lib";
        CloneNativePlan.Plan cp = CloneNativePlan.plan(chrome);
        check("chrome primary 保留宿主 x86_64", "x86_64".equals(cp.primaryCpuAbi));
        check("chrome secondary 异位宽清除", cp.secondaryCpuAbi == null);
        check("chrome 共享库保留 trichrome",
                cp.sharedLibraryFiles.contains(
                        "/data/app/com.google.android.trichrome/TrichromeLibrary.apk"));
        check("chrome apache legacy 补入不替换",
                cp.sharedLibraryFiles.contains(CloneNativePlan.APACHE_LEGACY_Q)
                        && cp.sharedLibraryFiles.size() == 2);
        check("chrome 宿主 lib 目录空→解压到容器目录",
                cp.extractNativeLibs && cp.nativeLibraryDir.equals(chrome.containerAppLibDir));

        // split 形态：base 无库、split_config 有 arm64 库、x86_64 宿主转译
        CloneNativePlan.Input split = new CloneNativePlan.Input();
        split.cloneRef = true;
        split.hostPrimaryCpuAbi = "arm64-v8a";
        split.hostNativeLibraryDir = "/data/app/x/lib/arm64";
        split.hostNativeDirReadable = true;
        split.hostSplitDirs = Arrays.asList("/data/app/x/split_config.arm64_v8a.apk");
        split.hostSplitNames = Arrays.asList("config.arm64_v8a");
        split.splitLibAbis = new LinkedHashSet<>(Arrays.asList("arm64-v8a"));
        split.supportedAbis = new String[]{"x86_64", "x86"};
        split.containerAppLibDir = "/container/lib";
        CloneNativePlan.Plan sp = CloneNativePlan.plan(split);
        check("split 库计入 ABI（不被 base-only 扫描漏掉）",
                "arm64-v8a".equals(sp.primaryCpuAbi));
        check("split 显式注入", sp.splitSourceDirs.size() == 1
                && sp.splitNames.size() == 1);
        check("split 宿主 lib 目录可读→保留不解压",
                !sp.extractNativeLibs && sp.nativeLibraryDir.equals("/data/app/x/lib/arm64"));

        // 文件装入：容器目录 + 解压，宿主 split 缺失警告
        CloneNativePlan.Input file = new CloneNativePlan.Input();
        file.cloneRef = false;
        file.baseLibAbis = new LinkedHashSet<>(Arrays.asList("arm64-v8a"));
        file.hostSplitDirs = Arrays.asList("/data/app/y/split.apk");
        file.supportedAbis = new String[]{"x86_64", "x86"};
        file.containerAppLibDir = "/container/lib";
        CloneNativePlan.Plan fp = CloneNativePlan.plan(file);
        check("文件装入 primary 按偏好选转译 arm64", "arm64-v8a".equals(fp.primaryCpuAbi));
        check("文件装入解压到容器目录", fp.extractNativeLibs
                && fp.nativeLibraryDir.equals("/container/lib"));
        check("文件装入 split 缺失警告", !fp.warnings.isEmpty());

        // base+split 无库但有共享库：保留宿主 ABI + 警告
        CloneNativePlan.Input sharedOnly = new CloneNativePlan.Input();
        sharedOnly.cloneRef = true;
        sharedOnly.hostPrimaryCpuAbi = "x86_64";
        sharedOnly.hostNativeLibraryDir = "";
        sharedOnly.hostSharedLibraryFiles = Arrays.asList("/data/app/trichrome.apk");
        sharedOnly.supportedAbis = new String[]{"x86_64", "x86"};
        sharedOnly.containerAppLibDir = "/container/lib";
        CloneNativePlan.Plan shp = CloneNativePlan.plan(sharedOnly);
        check("共享库-only 保留宿主 ABI", "x86_64".equals(shp.primaryCpuAbi));
        check("共享库-only 警告齐全", shp.warnings.size() >= 2);

        System.out.println("V057PrepTest passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }
}
