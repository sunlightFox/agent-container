package com.lucian.agentcontainer.harness;

import com.lucian.agentcontainer.agent.Node;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 第 13 个目标：Chrome（guest）像电脑爬虫 skill（v0.4.11，纯逻辑 JVM 可测）。
 *
 * 通用机制，不写死单站：网址判定/规范化、欢迎页不登录跳过、页面状态分类
 * （欢迎/登录提示/新标签页/网页/错误页/权限/下载/菜单/标签切换）、
 * omnibox 定位、结构化提取（标题/描述/标题层级/链接 href/正文）、
 * 表单字段与链接候选、通用动作目录 open_url/web_search/extract/forward/
 * reload/tabs/click_link/fill_form/download/find。
 *
 * 诚实边界：Chrome 网页内容由合成器自绘，不在原生控件树里（与 WebView
 * innerText 不同，Chrome 不是 WebView）。控件树能读到的是浏览器外壳
 * （omnibox 当前 URL、工具栏、菜单、弹窗）；正文/链接结构化提取走宿主
 * 对当前 URL 的公开抓取并标注来源——JS 渲染/登录态/反爬页面抓取结果
 * 可能与 Chrome 内所见不同，提取结果必须带来源标注，不冒充 Chrome DOM。
 * 不绕登录/验证码/风控：登录墙只判定并如实报告，欢迎页只点
 * 「不使用账号/No thanks」类跳过项，绝不点登录/同步开启。
 */
public final class BrowserSkill {
    private BrowserSkill() {}

    public static final String CHROME_PKG = "com.android.chrome";
    public static final String[] BROWSER_PKGS = {
            "com.android.chrome", "com.chrome.beta", "com.chrome.dev",
            "com.chrome.canary", "com.google.android.apps.chrome"
    };

    public static boolean isBrowser(String pkg) {
        if (pkg == null) return false;
        for (String p : BROWSER_PKGS) if (p.equals(pkg.trim())) return true;
        return false;
    }

    /** 容器内已装浏览器优先序选一个；都没有返回 null。 */
    public static String pickBrowser(List<String> installed) {
        if (installed == null) return null;
        for (String p : BROWSER_PKGS) if (installed.contains(p)) return p;
        return null;
    }

    // ---------------- 网址判定 / 规范化 ----------------

    private static final Pattern HOST_LIKE = Pattern.compile(
            "^([a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}(:\\d+)?([/?#].*)?$");
    private static final Pattern IP_LIKE = Pattern.compile(
            "^\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?([/?#].*)?$");

    /** 输入像网址（有 scheme / 域名形态 / IP / localhost）而非搜索词。 */
    public static boolean isUrlLike(String input) {
        if (input == null) return false;
        String s = input.trim();
        if (s.isEmpty() || s.contains(" ") || s.contains("\n")) return false;
        String low = s.toLowerCase();
        if (low.startsWith("http://") || low.startsWith("https://")) return true;
        if (low.startsWith("localhost") || IP_LIKE.matcher(s).matches()) return true;
        return HOST_LIKE.matcher(s).matches();
    }

    /**
     * 规范化为可打开 URL：网址补 https://（localhost/IP 补 http://）；
     * 非网址返回 null（调用方走 web_search，不要把搜索词当网址硬开）。
     */
    public static String normalizeUrl(String input) {
        if (!isUrlLike(input)) return null;
        String s = input.trim();
        String low = s.toLowerCase();
        if (low.startsWith("http://") || low.startsWith("https://")) return s;
        if (low.startsWith("localhost") || IP_LIKE.matcher(s).matches()) return "http://" + s;
        return "https://" + s;
    }

    /** 通用搜索 URL（引擎可换，不写死单站结果页结构）。 */
    public static String searchUrl(String query, String engine) {
        String q;
        try { q = URLEncoder.encode(query == null ? "" : query.trim(), "UTF-8"); }
        catch (Exception e) { q = query == null ? "" : query.trim(); }
        String e = engine == null ? "" : engine.trim().toLowerCase();
        switch (e) {
            case "bing": return "https://www.bing.com/search?q=" + q;
            case "duckduckgo": case "ddg": return "https://duckduckgo.com/?q=" + q;
            case "baidu": return "https://www.baidu.com/s?wd=" + q;
            default: return "https://www.google.com/search?q=" + q;
        }
    }

    public static String hostOf(String url) {
        try { return new URL(url).getHost(); } catch (Exception e) { return ""; }
    }

    // ---------------- 页面状态分类 ----------------

    public enum PageKind {
        WELCOME, SIGNIN_PROMPT, NTP, WEB, ERROR_PAGE, PERMISSION_PROMPT,
        DOWNLOAD_PROMPT, MENU, TAB_SWITCHER, UNKNOWN
    }

    public static final class PageState {
        public final PageKind kind;
        public final String evidence;
        public final String omniboxUrl;   // omnibox 当前文字（可能只是域名）
        PageState(PageKind k, String ev, String url) {
            kind = k; evidence = ev; omniboxUrl = url == null ? "" : url;
        }
        public String describe() {
            return kind.name() + "（" + evidence + "）"
                    + (omniboxUrl.isEmpty() ? "" : " omnibox=" + omniboxUrl);
        }
    }

    /** 欢迎/首次运行强特征（中英，候选以控件树为准）。 */
    public static final String[] WELCOME_MARKERS = {
            "Welcome to Chrome", "欢迎使用 Chrome", "欢迎使用Chrome",
            "Use Chrome without an account", "不使用账号", "无需账号",
            "Make Chrome your own", "Turn on sync", "开启同步"
    };
    /** 欢迎页不登录跳过候选（只点这些，绝不点登录/同步开启）。 */
    public static final String[] WELCOME_SKIP_TEXTS = {
            "Use without an account", "不使用账号", "无需账号使用",
            "No thanks", "不用了", "暂不", "Skip", "跳过",
            "Use Chrome without an account"
    };
    /** 明确禁止自动点的登录/同步开启文字（防误点登录）。 */
    public static final String[] NEVER_AUTO_CLICK = {
            "Sign in", "登录", "Turn on sync", "开启同步", "Yes, I'm in",
            "同意并继续登录", "Add account", "添加账号"
    };
    public static final String[] ERROR_MARKERS = {
            "ERR_", "This site can't be reached", "无法访问此网站",
            "找不到服务器", "DNS_PROBE", "网页无法打开", "No internet",
            "没有网络连接", "ERR_NAME_NOT_RESOLVED", "ERR_CONNECTION"
    };
    public static final String[] PERMISSION_MARKERS = {
            "wants to use your location", "想要使用您的位置", "使用您的位置信息",
            "Allow", "Block", "允许", "阻止", "notifications", "通知权限"
    };
    public static final String[] DOWNLOAD_MARKERS = {
            "Download anyway", "仍然下载", "下载文件", "Keep", "保留文件",
            "This type of file can harm", "此类文件可能会损害"
    };
    public static final String[] NTP_MARKERS = {
            "Search or type URL", "搜索或输入网址", "New tab", "新标签页",
            "Discover", "探索"
    };

    private static String firstHit(List<String> texts, String[] markers) {
        for (String t : texts) {
            if (t == null) continue;
            for (String m : markers) if (t.contains(m)) return m;
        }
        return null;
    }

    /** omnibox 节点：id 含 url_bar/search_box，或上半屏宽 EditText。 */
    public static Node findOmnibox(Node root) {
        if (root == null) return null;
        List<Node> flat = new ArrayList<>();
        flatten(root, flat);
        for (Node n : flat) {
            String id = n.id == null ? "" : n.id.toLowerCase();
            if (n.visible && (id.contains("url_bar") || id.contains("search_box")
                    || id.equals("url_bar") || id.contains("omnibox"))) return n;
        }
        Node best = null; int bestW = 0;
        for (Node n : flat) {
            if (!n.visible || !n.editable || n.bounds == null) continue;
            if (n.bounds[1] > 400) continue;
            int w = n.bounds[2] - n.bounds[0];
            if (w > bestW) { bestW = w; best = n; }
        }
        return best;
    }

    public static String omniboxText(Node root) {
        Node o = findOmnibox(root);
        if (o == null) return "";
        String t = o.text == null ? "" : o.text.trim();
        if (!t.isEmpty()) return t;
        return o.desc == null ? "" : o.desc.trim();
    }

    /**
     * 页面分类：欢迎 > 错误 > 下载 > 权限 > 标签切换/菜单 > 新标签页 >
     * 登录提示 > 网页（omnibox 有域名）> 未知。证据必带命中文字/omnibox，
     * 不凭 Activity 名猜（Chrome Activity 名版本间会变）。
     */
    public static PageState classify(Node root, String activity) {
        if (root == null) return new PageState(PageKind.UNKNOWN, "无控件树", "");
        List<String> texts = root.collectTexts();
        String omni = omniboxText(root);
        String hit;
        if ((hit = firstHit(texts, WELCOME_MARKERS)) != null
                && findWelcomeSkip(root) != null)
            return new PageState(PageKind.WELCOME, "欢迎页特征「" + hit + "」+有跳过项", omni);
        if ((hit = firstHit(texts, ERROR_MARKERS)) != null)
            return new PageState(PageKind.ERROR_PAGE, "错误页特征「" + hit + "」", omni);
        if ((hit = firstHit(texts, DOWNLOAD_MARKERS)) != null)
            return new PageState(PageKind.DOWNLOAD_PROMPT, "下载提示「" + hit + "」", omni);
        boolean permSite = false;
        for (String t : texts) if (t != null && (t.contains("location") || t.contains("位置")
                || t.contains("notifications") || t.contains("通知"))) permSite = true;
        if (permSite && firstHit(texts, new String[]{"Allow", "Block", "允许", "阻止"}) != null
                && omni.isEmpty())
            return new PageState(PageKind.PERMISSION_PROMPT, "站点权限弹窗（允许/阻止）", omni);
        if (findByDesc(root, TAB_SWITCHER_DESCS) != null && texts.size() > 3
                && firstHit(texts, new String[]{"New tab", "新标签页", "Close tab", "关闭标签"}) != null
                && omni.isEmpty())
            return new PageState(PageKind.TAB_SWITCHER, "标签切换界面", omni);
        if (firstHit(texts, new String[]{"New tab", "新标签页", "History", "历史记录",
                "Downloads", "下载内容", "Bookmarks", "书签", "Settings", "设置"}) != null
                && omni.isEmpty() && findOmnibox(root) == null)
            return new PageState(PageKind.MENU, "浏览器菜单已展开", omni);
        if (!omni.isEmpty() && (isUrlLike(omni) || omni.contains(".")))
            return new PageState(PageKind.WEB, "omnibox 显示当前站点", omni);
        if ((hit = firstHit(texts, NTP_MARKERS)) != null)
            return new PageState(PageKind.NTP, "新标签页特征「" + hit + "」", omni);
        if ((hit = firstHit(texts, new String[]{"Sign in to Chrome", "登录 Chrome",
                "登录以同步", "Sign in to sync"})) != null)
            return new PageState(PageKind.SIGNIN_PROMPT, "登录提示「" + hit + "」（不登录继续）", omni);
        if ((hit = firstHit(texts, WELCOME_MARKERS)) != null)
            return new PageState(PageKind.WELCOME, "欢迎页特征「" + hit + "」（未找到跳过项）", omni);
        return new PageState(PageKind.UNKNOWN,
                "无强特征（activity=" + (activity == null ? "" : activity)
                        + "，控件文字 " + texts.size() + " 条）", omni);
    }

    /** 欢迎页跳过按钮（精确优先；命中禁止词的节点绝不返回）。 */
    public static Node findWelcomeSkip(Node root) {
        if (root == null) return null;
        List<Node> flat = new ArrayList<>();
        flatten(root, flat);
        for (String w : WELCOME_SKIP_TEXTS) {
            for (Node n : flat) {
                if (!n.visible) continue;
                String t = n.text == null ? "" : n.text.trim();
                String d = n.desc == null ? "" : n.desc.trim();
                if ((t.equals(w) || d.equals(w)) && !isNeverAutoClick(t + " " + d)) return n;
            }
        }
        for (String w : WELCOME_SKIP_TEXTS) {
            for (Node n : flat) {
                if (!n.visible || !n.clickable) continue;
                String t = n.text == null ? "" : n.text;
                if (t.contains(w) && !isNeverAutoClick(t)) return n;
            }
        }
        return null;
    }

    public static boolean isNeverAutoClick(String text) {
        if (text == null) return false;
        // 「不使用账号」含「账号」但不是登录动作，先放行跳过词
        for (String w : WELCOME_SKIP_TEXTS) if (text.trim().equals(w)) return false;
        for (String w : NEVER_AUTO_CLICK) if (text.contains(w)) return true;
        return false;
    }

    // ---------------- 工具栏候选（前进/刷新/标签/菜单） ----------------

    public static final String[] FORWARD_DESCS = {"Forward", "前进"};
    public static final String[] RELOAD_DESCS = {"Reload", "Refresh", "刷新", "重新加载"};
    public static final String[] TAB_SWITCHER_DESCS = {
            "Switch or close tabs", "切换或关闭标签页", "标签页", "Tabs"};
    public static final String[] MENU_DESCS = {"More options", "更多选项", "Customize and control"};

    public static Node findByDesc(Node root, String[] descs) {
        if (root == null) return null;
        List<Node> flat = new ArrayList<>();
        flatten(root, flat);
        for (String w : descs) {
            for (Node n : flat) {
                if (!n.visible) continue;
                String d = n.desc == null ? "" : n.desc.trim();
                String t = n.text == null ? "" : n.text.trim();
                if (d.equals(w) || t.equals(w)) return n;
            }
        }
        for (String w : descs) {
            for (Node n : flat) {
                if (!n.visible) continue;
                String d = n.desc == null ? "" : n.desc;
                if (d.contains(w)) return n;
            }
        }
        return null;
    }

    /** 表单字段（控件树内可输入项；网页表单多在自绘层，此为外壳/原生部分）。 */
    public static List<Node> formFields(Node root) {
        List<Node> out = new ArrayList<>();
        if (root == null) return out;
        List<Node> flat = new ArrayList<>();
        flatten(root, flat);
        for (Node n : flat) if (n.visible && n.editable) out.add(n);
        return out;
    }

    // ---------------- 结构化提取（HTML） ----------------

    public static final class Link {
        public final String text; public final String href;
        Link(String t, String h) { text = t; href = h; }
    }

    public static final class Extract {
        public String url = "";
        public String title = "";
        public String description = "";
        public final List<String> headings = new ArrayList<>();
        public final List<Link> links = new ArrayList<>();
        public String text = "";
        public String source = "";

        public String format(int maxLinks, int maxText) {
            StringBuilder sb = new StringBuilder();
            sb.append("[extract] url=").append(url)
              .append("\n标题：").append(title.isEmpty() ? "（无）" : title);
            if (!description.isEmpty()) sb.append("\n描述：").append(clip(description, 300));
            if (!headings.isEmpty()) {
                sb.append("\n标题层级：");
                for (String h : headings) sb.append("\n  ").append(h);
            }
            sb.append("\n链接（").append(links.size()).append(" 条，href 已绝对化）：");
            int n = 0;
            for (Link l : links) {
                if (n++ >= maxLinks) { sb.append("\n  …（其余链接截断）"); break; }
                sb.append("\n  ").append(n).append(". ")
                  .append(l.text.isEmpty() ? "（无锚文本）" : clip(l.text, 80))
                  .append(" -> ").append(l.href);
            }
            sb.append("\n正文（截断）：\n").append(clip(text, maxText));
            if (!source.isEmpty()) sb.append("\n来源：").append(source);
            return sb.toString();
        }
    }

    private static final Pattern TITLE_P = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");
    private static final Pattern META_DESC_P = Pattern.compile(
            "(?is)<meta[^>]+(?:name|property)\\s*=\\s*[\"'](?:description|og:description)[\"'][^>]*content\\s*=\\s*[\"'](.*?)[\"']"
            + "|<meta[^>]+content\\s*=\\s*[\"'](.*?)[\"'][^>]*(?:name|property)\\s*=\\s*[\"'](?:description|og:description)[\"']");
    private static final Pattern HEADING_P = Pattern.compile("(?is)<h([1-3])[^>]*>(.*?)</h\\1>");
    private static final Pattern LINK_P = Pattern.compile(
            "(?is)<a\\s[^>]*href\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')[^>]*>(.*?)</a>");

    /** HTML 结构化提取：标题/描述/h1-h3/链接（相对 href 按 base 绝对化、去重）/正文。 */
    public static Extract extractHtml(String html, String baseUrl) {
        Extract ex = new Extract();
        ex.url = baseUrl == null ? "" : baseUrl;
        if (html == null) html = "";
        // script/style 里的伪链接/伪标题不算页面结构，先剥离再提取
        html = html.replaceAll("(?is)<script.*?</script>", " ")
                .replaceAll("(?is)<style.*?</style>", " ");
        Matcher tm = TITLE_P.matcher(html);
        if (tm.find()) ex.title = cleanText(tm.group(1));
        Matcher dm = META_DESC_P.matcher(html);
        if (dm.find()) ex.description = cleanText(dm.group(1) != null ? dm.group(1) : dm.group(2));
        Matcher hm = HEADING_P.matcher(html);
        Set<String> seenH = new LinkedHashSet<>();
        while (hm.find() && ex.headings.size() < 30) {
            String h = "h" + hm.group(1) + " " + cleanText(hm.group(2));
            if (h.length() > 3 && seenH.add(h)) ex.headings.add(h);
        }
        Matcher lm = LINK_P.matcher(html);
        Set<String> seenHref = new LinkedHashSet<>();
        while (lm.find() && ex.links.size() < 200) {
            String href = lm.group(1) != null ? lm.group(1) : lm.group(2);
            if (href == null) continue;
            href = decodeEntities(href.trim());
            String low = href.toLowerCase();
            if (href.isEmpty() || href.startsWith("#") || low.startsWith("javascript:")
                    || low.startsWith("data:")) continue;
            String abs = resolveHref(baseUrl, href);
            if (abs == null || !seenHref.add(abs)) continue;
            ex.links.add(new Link(cleanText(lm.group(3)), abs));
        }
        ex.text = htmlToText(html);
        return ex;
    }

    public static String resolveHref(String baseUrl, String href) {
        try {
            if (baseUrl == null || baseUrl.isEmpty()) return href;
            return new URL(new URL(baseUrl), href).toString();
        } catch (Exception e) { return null; }
    }

    public static String htmlToText(String html) {
        if (html == null) return "";
        String s = html.replaceAll("(?is)<script.*?</script>", " ")
                .replaceAll("(?is)<style.*?</style>", " ")
                .replaceAll("(?is)<noscript.*?</noscript>", " ")
                .replaceAll("(?is)<svg.*?</svg>", " ")
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</(p|div|li|h[1-6]|tr|section|article)>", "\n")
                .replaceAll("<[^>]+>", " ");
        s = decodeEntities(s);
        s = s.replaceAll("[ \\t\\x0B\\f]+", " ").replaceAll("\\n\\s*\\n+", "\n\n");
        return s.trim();
    }

    public static String cleanText(String htmlFragment) {
        if (htmlFragment == null) return "";
        return decodeEntities(htmlFragment.replaceAll("<[^>]+>", " "))
                .replaceAll("\\s+", " ").trim();
    }

    public static String decodeEntities(String s) {
        if (s == null) return "";
        return s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&apos;", "'");
    }

    /** 控件树侧提取（外壳文字/表单/可点项），与 HTML 提取互补并标注。 */
    public static String extractTree(Node root) {
        if (root == null) return "[extract-tree] 无控件树";
        List<String> texts = root.collectTexts();
        List<Node> fields = formFields(root);
        StringBuilder sb = new StringBuilder("[extract-tree] 控件文字 ")
                .append(texts.size()).append(" 条，表单字段 ").append(fields.size()).append(" 个");
        for (Node f : fields) {
            sb.append("\n  表单 #").append(f.index)
              .append(f.id.isEmpty() ? "" : " id=" + f.id)
              .append(" text=\"").append(clip(f.text, 60)).append('"')
              .append(f.desc.isEmpty() ? "" : " desc=\"" + clip(f.desc, 60) + "\"");
        }
        sb.append("\n可见文字（截断）：");
        int n = 0;
        for (String t : texts) {
            if (t == null || t.trim().isEmpty()) continue;
            if (n++ >= 60) { sb.append("\n  …"); break; }
            sb.append("\n  ").append(clip(t.trim(), 120));
        }
        return sb.toString();
    }

    // ---------------- 动作目录 / skill 提示 ----------------

    /** 通用浏览器动作目录（open_url/search/extract 等，不写死单站）。 */
    public static Map<String, String> catalog() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("open_url", "{\"action\":\"open_url\",\"uri\":\"https://example.com\"} 打开网址并判定页面状态（欢迎页自动不登录跳过）");
        m.put("web_search", "{\"action\":\"web_search\",\"text\":\"关键词\"} 在 Chrome 里搜索（engine 可选 google/bing/duckduckgo/baidu）");
        m.put("extract", "{\"action\":\"extract\"} 提取当前页标题/链接href/正文结构化（uri 可指定）");
        m.put("snapshot", "{\"action\":\"snapshot\"} 读浏览器外壳控件树+页面分类");
        m.put("scroll", "{\"action\":\"swipe\",\"direction\":\"up/down\"} 滚动页面");
        m.put("back", "{\"action\":\"back\"} 后退");
        m.put("forward", "{\"action\":\"forward\"} 前进（工具栏/菜单候选）");
        m.put("reload", "{\"action\":\"reload\"} 刷新（菜单候选）");
        m.put("tabs", "点标签切换按钮看标签列表（click desc=Switch or close tabs/切换或关闭标签页），新标签走菜单 New tab");
        m.put("click_link", "extract 拿到链接后 open_url 该 href，或 snapshot 后 click 对应控件 index/text");
        m.put("fill_form", "snapshot 找表单字段 index 后 input；提交类按钮是危险动作需确认");
        m.put("download", "下载提示出现时 snapshot 确认；Keep/仍然下载 需用户确认后 click，不自动下载");
        m.put("find", "extract 后在正文/链接里定位关键词；页面内查找走菜单 Find in page");
        return m;
    }

    public static String catalogText() {
        StringBuilder sb = new StringBuilder("Chrome 爬虫动作目录（通用，不写死单站）：\n");
        for (Map.Entry<String, String> e : catalog().entrySet())
            sb.append("- ").append(e.getKey()).append("：").append(e.getValue()).append('\n');
        return sb.toString().trim();
    }

    public static String skillPrompt() {
        return "浏览器爬虫 skill（Chrome guest，像电脑爬虫一样用）：\n"
                + "1. 先 open_url 打开网址（或 web_search 搜索），看返回的页面分类判定："
                + "WELCOME 已自动不登录跳过、ERROR_PAGE 如实报错误、WEB 才继续提取。\n"
                + "2. extract 拿结构化标题/链接 href/正文；链接跳转用 open_url 打开 href，"
                + "不要凭记忆编 URL。\n"
                + "3. 滚动 swipe、后退 back、前进 forward、刷新 reload、标签 tabs、"
                + "表单先 snapshot 找字段再 input、下载与提交需用户确认。\n"
                + "4. Chrome 网页内容不在原生控件树，extract 正文来自公开抓取并标注来源；"
                + "JS 渲染/登录墙/反爬抓不到时如实说明，不绕登录/验证码/风控，不编造正文。\n"
                + catalogText();
    }

    private static void flatten(Node n, List<Node> out) {
        out.add(n);
        for (Node c : n.children) flatten(c, out);
    }

    static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }
}
