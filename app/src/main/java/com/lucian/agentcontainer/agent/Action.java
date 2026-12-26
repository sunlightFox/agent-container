package com.lucian.agentcontainer.agent;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Agent 动作（纯 Java）：模型输出严格 JSON，解析容错 + 校验 + 危险检测。 */
public final class Action {
    public String type = "";
    public String pkg = "";        // open_app 目标包名（缺省为当前目标 App）
    public String page = "";       // open_page Activity 类名 / 深链接 URI
    public int index = -1;         // click/input 控件 index
    public String text = "";       // click 按文字 / input 输入内容 / send_broadcast action
    public String id = "";         // click/input 按资源 id
    public String direction = "";  // swipe: up/down/left/right
    public int ms = 800;           // wait 毫秒
    public String reason = "";     // 模型给的理由（日志可见）
    public String summary = "";    // finish 总结
    // 全权限扩展动作参数
    public String uri = "";        // call_provider / read_guest_file 路径 / list_guest_dir 路径
    public String op = "";         // call_provider: query/insert/update/delete/call
    public String component = "";  // send_broadcast 显式组件 pkg/class
    public String permission = ""; // grant_permission 权限名
    public Map<String, Object> values; // provider values / broadcast extras（字符串值）
    public String where = "";      // provider selection
    public String mode = "";       // click 模式：touch=真点触摸分发（v0.4.10 搜索占位）

    public static final Set<String> TYPES = new HashSet<>(Arrays.asList(
            "open_app", "open_page", "click", "input", "swipe", "back", "wait", "finish",
            "snapshot", "key",
            // v0.4.11 Chrome 爬虫通用动作（BrowserSkill 目录）
            "open_url", "web_search", "extract", "forward", "reload",
            "tabs", "download", "fill_form", "install_apk", "download_apk",
            "send_broadcast", "call_provider", "grant_permission", "read_guest_file", "list_guest_dir"));

    /** 危险词：出现在目标控件文字/输入内容/广播 action/provider op 中时，执行前必须用户确认。 */
    private static final String[] DANGER_WORDS = {
            "发送", "支付", "付款", "转账", "删除", "发布", "提交订单", "下单", "购买", "提现",
            "注销", "解绑", "清空", "格式化", "send", "pay", "delete", "publish", "transfer",
            "checkout", "purchase", "withdraw", "remove account",
            "提交", "仍然下载", "安装", "下载", "克隆", "submit", "install"
    };

    public static Action parse(String modelOutput) {
        Map<String, Object> m = Json.extractObject(modelOutput);
        Action a = new Action();
        a.type = Json.str(m, "action", Json.str(m, "type", "")).trim().toLowerCase();
        a.pkg = Json.str(m, "package", Json.str(m, "pkg", "")).trim();
        a.page = Json.str(m, "page", Json.str(m, "activity", Json.str(m, "uri_page", ""))).trim();
        a.index = Json.integer(m, "index", -1);
        a.text = Json.str(m, "text", "");
        // v0.4.9 key 字段修：远程/模型常发 {"action":"key","key":"back"}，
        // 旧版只读 text，key 字段被丢弃后默认 enter（back 变 enter）。
        // key/keyName/name 显式字段优先于 text。
        if ("key".equals(a.type)) {
            String kf = Json.str(m, "key", Json.str(m, "keyName", Json.str(m, "name", ""))).trim();
            if (!kf.isEmpty()) a.text = kf;
        }
        a.id = Json.str(m, "id", "").trim();
        a.direction = Json.str(m, "direction", "up").trim().toLowerCase();
        a.ms = Json.integer(m, "ms", 800);
        a.reason = Json.str(m, "reason", "");
        a.summary = Json.str(m, "summary", "");
        a.uri = Json.str(m, "uri", Json.str(m, "path", "")).trim();
        a.op = Json.str(m, "op", "").trim().toLowerCase();
        a.component = Json.str(m, "component", "").trim();
        a.permission = Json.str(m, "permission", "").trim();
        a.where = Json.str(m, "where", "");
        a.mode = Json.str(m, "mode", "").trim().toLowerCase();
        // v0.4.11 web_search 搜索引擎名（google/bing/duckduckgo/baidu）复用 component
        if ("web_search".equals(a.type) && a.component.isEmpty())
            a.component = Json.str(m, "engine", "").trim().toLowerCase();
        Object v = m.get("values");
        if (v == null) v = m.get("extras");
        if (v instanceof Map) a.values = Json.castMap(v);
        if (a.page.isEmpty() && "open_page".equals(a.type)) a.page = a.uri;
        a.validate();
        return a;
    }

    public void validate() {
        if (!TYPES.contains(type)) throw new IllegalArgumentException("未知动作类型：" + type);
        switch (type) {
            case "click":
                if (index < 0 && text.isEmpty() && id.isEmpty())
                    throw new IllegalArgumentException("click 需要 index/text/id 之一");
                break;
            case "input":
            case "fill_form":
                if (index < 0 && id.isEmpty())
                    throw new IllegalArgumentException(type + " 需要 index/id 且 text 为输入内容");
                break;
            case "install_apk":
            case "download_apk":
                if (uri.isEmpty()) uri = text.trim();
                if (uri.isEmpty()) throw new IllegalArgumentException(type + " 需要 uri（官方 APK 链接）");
                break;
            case "tabs":
            case "download":
                break;
            case "open_page":
                if (page.isEmpty()) throw new IllegalArgumentException("open_page 需要 page");
                break;
            case "swipe":
                if (!Arrays.asList("up", "down", "left", "right").contains(direction))
                    throw new IllegalArgumentException("swipe direction 须为 up/down/left/right");
                break;
            case "wait":
                if (ms < 0 || ms > 30000) ms = Math.max(0, Math.min(30000, ms));
                break;
            case "key":
                // v0.4.8：按键动作（搜索回车提交等），text 为键名
                if (text.isEmpty()) text = "enter";
                text = text.trim().toLowerCase();
                if (!Arrays.asList("enter", "search", "done", "back").contains(text))
                    throw new IllegalArgumentException("key 须为 enter/search/done/back，收到 " + text);
                break;
            case "snapshot":
            case "forward":
            case "reload":
            case "extract":
                break;
            case "open_url":
                if (uri.isEmpty()) uri = text.trim();
                if (uri.isEmpty()) throw new IllegalArgumentException("open_url 需要 uri");
                break;
            case "web_search":
                if (text.trim().isEmpty()) throw new IllegalArgumentException("web_search 需要 text 关键词");
                break;
            case "send_broadcast":
                if (text.isEmpty() && component.isEmpty())
                    throw new IllegalArgumentException("send_broadcast 需要 text(action) 或 component");
                break;
            case "call_provider":
                if (uri.isEmpty()) throw new IllegalArgumentException("call_provider 需要 uri");
                if (!Arrays.asList("query", "insert", "update", "delete", "call").contains(op))
                    throw new IllegalArgumentException("call_provider op 须为 query/insert/update/delete/call");
                break;
            case "grant_permission":
                if (permission.isEmpty()) throw new IllegalArgumentException("grant_permission 需要 permission");
                break;
            case "read_guest_file":
            case "list_guest_dir":
                if (uri.isEmpty()) throw new IllegalArgumentException(type + " 需要 path");
                if (uri.contains("..")) throw new IllegalArgumentException("路径不允许 ..");
                break;
            default:
                break;
        }
    }

    /** 危险词命中判定（v0.4.5 远程/本地命令复用同一危险词表）。 */
    public static boolean containsDangerWord(String s) {
        if (s == null || s.isEmpty()) return false;
        String hay = s.toLowerCase();
        for (String w : DANGER_WORDS) if (hay.contains(w.toLowerCase())) return true;
        return false;
    }

    /** 危险判定：写类 provider 操作、授权、危险词命中（结合目标控件文字 targetText）。 */
    public boolean isDangerous(String targetText) {
        if ("call_provider".equals(type) && !"query".equals(op)) return true;
        if ("grant_permission".equals(type)) return true;
        if ("install_apk".equals(type) || "download_apk".equals(type)
                || "download".equals(type)) return true;
        if (targetText != null && targetText.trim().equalsIgnoreCase("Keep")) return true;
        return containsDangerWord(text + " " + (targetText == null ? "" : targetText) + " " + component);
    }

    public String describe() {
        StringBuilder sb = new StringBuilder(type);
        if (!pkg.isEmpty()) sb.append(" pkg=").append(pkg);
        if (!page.isEmpty()) sb.append(" page=").append(page);
        if (index >= 0) sb.append(" #").append(index);
        if (!id.isEmpty()) sb.append(" id=").append(id);
        if (!text.isEmpty()) sb.append(" text=\"").append(Node.clip(text, 60)).append('"');
        if ("swipe".equals(type)) sb.append(' ').append(direction);
        if (!uri.isEmpty()) sb.append(" uri=").append(uri);
        if (!op.isEmpty()) sb.append(" op=").append(op);
        if (!permission.isEmpty()) sb.append(" permission=").append(permission);
        if (!reason.isEmpty()) sb.append("（").append(Node.clip(reason, 80)).append('）');
        return sb.toString();
    }
}
