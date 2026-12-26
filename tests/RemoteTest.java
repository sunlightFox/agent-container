import com.lucian.agentcontainer.remote.RemoteLogic;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;

/** v0.4.5 远程控制纯逻辑测试：令牌哈希校验、私有地址判定、危险判定、HTTP 解析。 */
public class RemoteTest {
    static int passed = 0, failed = 0;
    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    public static void main(String[] args) throws Exception {
        // 私有地址判定：Tailscale 100.64/10 边界
        check("tailscale 100.64.0.1", RemoteLogic.isTailscale("100.64.0.1"));
        check("tailscale 100.127.255.254", RemoteLogic.isTailscale("100.127.255.254"));
        check("not tailscale 100.63.0.1", !RemoteLogic.isTailscale("100.63.0.1"));
        check("not tailscale 100.128.0.1", !RemoteLogic.isTailscale("100.128.0.1"));
        check("private 10/8", RemoteLogic.isPrivate("10.0.0.5"));
        check("private 192.168/16", RemoteLogic.isPrivate("192.168.1.20"));
        check("private 172.16/12 low", RemoteLogic.isPrivate("172.16.0.1"));
        check("private 172.16/12 high", RemoteLogic.isPrivate("172.31.255.1"));
        check("not private 172.32", !RemoteLogic.isPrivate("172.32.0.1"));
        check("not private 172.15", !RemoteLogic.isPrivate("172.15.0.1"));
        check("not private public 8.8.8.8", !RemoteLogic.isPrivate("8.8.8.8"));
        check("not private loopback", !RemoteLogic.isPrivate("127.0.0.1"));
        check("not private linklocal", !RemoteLogic.isPrivate("169.254.1.1"));
        check("not private 192.167", !RemoteLogic.isPrivate("192.167.1.1"));
        check("not private garbage", !RemoteLogic.isPrivate("abc") && !RemoteLogic.isPrivate("1.2.3")
                && !RemoteLogic.isPrivate("1.2.3.256") && !RemoteLogic.isPrivate(null)
                && !RemoteLogic.isPrivate("::1"));

        // 选址优先级：Tailscale > 10/8 > 192.168 > 172.16；无私有拒绝（null）
        check("choose tailscale first", "100.100.1.2".equals(RemoteLogic.chooseBindAddress(
                Arrays.asList("192.168.1.5", "10.0.0.5", "100.100.1.2", "8.8.8.8"))));
        check("choose 10 over 192", "10.0.0.5".equals(RemoteLogic.chooseBindAddress(
                Arrays.asList("172.20.0.5", "192.168.1.5", "10.0.0.5"))));
        check("choose 192 over 172", "192.168.1.5".equals(RemoteLogic.chooseBindAddress(
                Arrays.asList("172.20.0.5", "192.168.1.5"))));
        check("choose none public only", RemoteLogic.chooseBindAddress(
                Arrays.asList("8.8.8.8", "1.1.1.1", "127.0.0.1")) == null);
        check("choose none empty", RemoteLogic.chooseBindAddress(Collections.emptyList()) == null);

        // 令牌：生成长度/字符集、哈希校验、错令牌/空令牌拒绝
        SecureRandom rnd = new SecureRandom();
        String token = RemoteLogic.generateToken(rnd);
        check("token length 32", token.length() == 32);
        check("token base64url", token.matches("[A-Za-z0-9_-]+"));
        check("token random differs", !token.equals(RemoteLogic.generateToken(rnd)));
        String hash = RemoteLogic.sha256Hex(token);
        check("hash hex 64", hash.length() == 64 && hash.matches("[0-9a-f]+"));
        check("hash not token", !hash.contains(token));
        check("token matches", RemoteLogic.tokenMatches(token, hash));
        check("wrong token rejected", !RemoteLogic.tokenMatches(token + "x", hash));
        check("empty token rejected", !RemoteLogic.tokenMatches("", hash)
                && !RemoteLogic.tokenMatches(null, hash));
        check("no stored hash rejected", !RemoteLogic.tokenMatches(token, "")
                && !RemoteLogic.tokenMatches(token, null));
        check("sha256 known vector", RemoteLogic.sha256Hex("abc").equals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"));

        // 危险判定（复用 Action 危险词表）
        check("command danger send", RemoteLogic.commandDangerous("/点 发送"));
        check("command danger publish input", RemoteLogic.commandDangerous("/输入 3 发布内容"));
        check("command safe page", !RemoteLogic.commandDangerous("/页面"));
        check("command safe click tab", !RemoteLogic.commandDangerous("/点 首页"));
        check("guest danger click text", RemoteLogic.guestActionDangerous(
                "{\"action\":\"click\",\"text\":\"支付\"}", ""));
        check("guest danger target text", RemoteLogic.guestActionDangerous(
                "{\"action\":\"click\",\"index\":3}", "删除"));
        check("guest danger provider write", RemoteLogic.guestActionDangerous(
                "{\"action\":\"call_provider\",\"op\":\"delete\",\"uri\":\"content://x\"}", ""));
        check("guest danger grant", RemoteLogic.guestActionDangerous(
                "{\"action\":\"grant_permission\",\"permission\":\"android.permission.CAMERA\"}", ""));
        check("guest safe swipe", !RemoteLogic.guestActionDangerous(
                "{\"action\":\"swipe\",\"direction\":\"up\"}", ""));
        check("guest safe click tab", !RemoteLogic.guestActionDangerous(
                "{\"action\":\"click\",\"text\":\"首页\"}", "首页"));
        check("guest unparsable dangerous", RemoteLogic.guestActionDangerous("not json", ""));

        // HTTP 请求解析
        String raw = "POST /command HTTP/1.1\r\nHost: 100.100.1.2:8765\r\n"
                + "X-Pair-Token: abc123\r\nContent-Type: application/json\r\n"
                + "Content-Length: 18\r\n\r\n{\"text\":\"/页面\"}  ";
        // body 实际 18 字节内含中文 6 字节：{"text":"/页面"} = 12+6=18
        RemoteLogic.HttpRequest req = RemoteLogic.parseRequest(
                new ByteArrayInputStream(raw.getBytes(StandardCharsets.UTF_8)));
        check("http method/path", req.method.equals("POST") && req.path.equals("/command"));
        check("http token header case-insensitive", req.header("X-Pair-Token").equals("abc123"));
        check("http body", req.body.equals("{\"text\":\"/页面\"}"));

        String get = "GET /health?x=1 HTTP/1.1\r\nX-Pair-Token: t\r\n\r\n";
        req = RemoteLogic.parseRequest(new ByteArrayInputStream(get.getBytes(StandardCharsets.UTF_8)));
        check("http get query stripped", req.method.equals("GET") && req.path.equals("/health")
                && req.body.isEmpty());

        boolean threw = false;
        try {
            RemoteLogic.parseRequest(new ByteArrayInputStream(new byte[0]));
        } catch (Exception e) { threw = true; }
        check("http empty rejected", threw);

        threw = false;
        String big = "POST /guest HTTP/1.1\r\nContent-Length: 99999999\r\n\r\n{}";
        try {
            RemoteLogic.parseRequest(new ByteArrayInputStream(big.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { threw = true; }
        check("http oversize body rejected", threw);

        // 响应 JSON 与包名校验、摘要
        check("response json ok", RemoteLogic.responseJson(true, "好").equals("{\"ok\":true,\"result\":\"好\"}"));
        check("response json fail", RemoteLogic.responseJson(false, "x").contains("\"ok\":false"));
        check("valid pkg", RemoteLogic.validPackage("com.xingin.xhs")
                && RemoteLogic.validPackage("tv.danmaku.bili"));
        check("invalid pkg", !RemoteLogic.validPackage("xhs") && !RemoteLogic.validPackage("../etc")
                && !RemoteLogic.validPackage("") && !RemoteLogic.validPackage(null));
        check("summarize clips", RemoteLogic.summarize("a  b\ncdefghij", 5).equals("a b c…"));

        System.out.println("RemoteTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
