import com.lucian.agentcontainer.agent.*;
import com.lucian.agentcontainer.harness.*;

/** v0.4.12 物理机实测修复纯逻辑测试：克隆候选/多进程 ping 评分。 */
public class V052Test {
    static int passed = 0, failed = 0;
    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }
    public static void main(String[] args) {
        // 克隆候选：第三方全列，系统应用须有桌面入口（Chrome 系统应用可勾选）
        check("third-party listed", CloneRef.isCloneCandidate(false, false));
        check("third-party launchable listed", CloneRef.isCloneCandidate(false, true));
        check("system chrome launchable listed", CloneRef.isCloneCandidate(true, true));
        check("system component hidden", !CloneRef.isCloneCandidate(true, false));

        // 多进程 ping 评分：有 Activity 主进程 > 无 Activity 主进程 > 子进程
        int mainAct = GuestHeal.pingScore("com.taobao.taobao", "com.taobao.taobao", "com.taobao.taobao");
        int mainNoAct = GuestHeal.pingScore("com.taobao.taobao", "", "com.taobao.taobao");
        int sub = GuestHeal.pingScore("com.sankuai.meituan", "", "com.sankuai.meituan:PinProcess");
        int subAct = GuestHeal.pingScore("com.autonavi.minimap", "com.autonavi.minimap", "com.autonavi.minimap:installerror");
        check("main+activity highest", mainAct > mainNoAct && mainAct > subAct);
        check("main no-activity beats subprocess", mainNoAct > sub);
        check("subprocess with activity beats main without", subAct > mainNoAct);
        check("other pkg zero", GuestHeal.pingScore("a.b", "c.d", "c.d") == 0);
        check("null safe", GuestHeal.pingScore(null, null, null) == 0);
        check("prefix not subprocess", GuestHeal.pingScore("com.a.b", "", "com.a.bc") == 0);

        // v0.4.13 淘宝 searchEdit 伪输入框
        Node root = new Node(); root.index=0; root.cls="FrameLayout"; root.visible=true; root.enabled=true;
        root.bounds=new int[]{0,0,1080,2337};
        Node pseudo = new Node(); pseudo.index=125; pseudo.cls="FontScaleTextView";
        pseudo.id="searchEdit"; pseudo.text="今年流行漂亮女装"; pseudo.clickable=true;
        pseudo.visible=true; pseudo.enabled=true; pseudo.editable=false;
        pseudo.bounds=new int[]{121,82,497,161};
        root.children.add(pseudo);
        Node found = AppAdapters.findEditable(root);
        check("pseudo searchEdit found", found != null && found.index==125);
        pseudo.text="手机";
        check("pseudo echo contains", AppAdapters.editableContains(root,"手机"));

        System.out.println("V052Test passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }
}
