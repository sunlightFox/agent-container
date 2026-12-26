package com.lucian.agentcontainer.harness;

import com.lucian.agentcontainer.agent.Node;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 常用 App 的专属适配层（v0.4.5 五 App + v0.4.7 淘宝，纯逻辑 JVM 可测）。
 *
 * 定位：通用控件树优先，适配只做「提示 + 候选定位」——已知 tab/入口文字、
 * 搜索/发布入口候选、登录墙特征检测、控件树不到之处的说明。
 * 入口文字是候选（App 版本间会变），一切以 snapshot 实际控件树为准；
 * 不写任何绕登录/验证码/风控的逻辑，登录墙只检测并如实提示。
 */
public final class AppAdapters {
    private AppAdapters() {}

    public static final class Adapter {
        public final String pkg;
        public final String name;
        public final String[] tabs;           // 已知 tab/主入口文字候选
        public final String[] searchTexts;    // 搜索入口文字候选
        public final String[] searchIdHints;  // 搜索框 id 关键词候选
        public final String[] publishTexts;   // 发布入口文字候选（危险动作，执行前确认）
        public final String[] loginWallTexts; // 登录墙强特征文字（命中即判定登录墙）
        public final String opaqueNotes;      // 通用控件树不到之处
        public final String strategy;         // 适配策略

        Adapter(String pkg, String name, String[] tabs, String[] searchTexts,
                String[] searchIdHints, String[] publishTexts, String[] loginWallTexts,
                String opaqueNotes, String strategy) {
            this.pkg = pkg; this.name = name; this.tabs = tabs;
            this.searchTexts = searchTexts; this.searchIdHints = searchIdHints;
            this.publishTexts = publishTexts; this.loginWallTexts = loginWallTexts;
            this.opaqueNotes = opaqueNotes; this.strategy = strategy;
        }
    }

    private static final Map<String, Adapter> BY_PKG = new LinkedHashMap<>();
    static {
        add(new Adapter("com.xingin.xhs", "小红书",
                new String[]{"首页", "发现", "消息", "我"},
                new String[]{"搜索", "搜索笔记、用户"},
                new String[]{"search", "et_search", "search_edit"},
                new String[]{"发布", "发布笔记", "＋", "+"},
                new String[]{"手机号登录", "验证码登录", "微信登录", "一键登录",
                        "登录后查看", "请先登录", "同意并登录", "登录/注册"},
                "笔记流为 RecyclerView+图片自绘，封面图内文字不在控件树；"
                        + "笔记详情正文多为自绘/WebView，控件树可能只到容器层。",
                "按文字定位底部 tab（首页/消息/我）；搜索先点顶部「搜索」入口再找可输入框；"
                        + "详情读不到正文时靠标题/作者等原生控件 + swipe，不要编造图片内容。"));
        add(new Adapter("tv.danmaku.bili", "哔哩哔哩",
                new String[]{"首页", "动态", "会员购", "我的"},
                new String[]{"搜索", "搜索视频、番剧"},
                new String[]{"search", "et_search", "search_src"},
                new String[]{"投稿", "发布", "＋", "+"},
                new String[]{"扫码登录", "密码登录", "短信登录", "立即登录",
                        "登录后查看", "请先登录", "登录/注册"},
                "视频播放器为 SurfaceView 自绘，画面与弹幕不在控件树；"
                        + "番剧/直播页多为 WebView 或自绘容器。",
                "按文字定位 tab（首页/动态/我的）；搜索点顶部搜索框输入；"
                        + "播放页靠标题/UP主/简介等原生控件判断，画面内容不要编造。"));
        add(new Adapter("com.sina.weibo", "微博",
                new String[]{"首页", "视频", "发现", "消息", "我"},
                new String[]{"搜索", "搜微博", "搜索微博"},
                new String[]{"search", "et_search", "search_edit"},
                new String[]{"发微博", "发布", "＋", "+"},
                new String[]{"手机号登录", "验证码登录", "微博登录", "立即登录",
                        "登录后查看", "请先登录", "登录/注册"},
                "信息流图片/视频为自绘，话题页与文章多为 WebView；"
                        + "控件树能到正文 TextView 的程度因页面而异。",
                "按文字定位 tab（首页/发现/消息/我）；搜索在「发现」页或顶部搜索框；"
                        + "发微博是发布类危险动作，执行前必须用户确认。"));
        add(new Adapter("com.zhihu.android", "知乎",
                new String[]{"首页", "关注", "推荐", "热榜", "消息", "我的"},
                new String[]{"搜索", "搜索问题、回答"},
                new String[]{"search", "et_search", "search_edit"},
                new String[]{"提问题", "写回答", "发布", "＋", "+"},
                new String[]{"手机号登录", "验证码登录", "微信登录", "登录后查看",
                        "请先登录", "同意并登录", "登录/注册"},
                "回答/文章正文多为 WebView 渲染，控件树可能只到 WebView 容器；"
                        + "视频回答为自绘播放器。",
                "按文字定位 tab（首页/热榜/消息/我的）；搜索点顶部「搜索」再输入；"
                        + "正文读不到时靠标题/作者/赞同数等原生控件，如实说明读不到正文。"));
        add(new Adapter("com.ss.android.ugc.aweme", "抖音",
                new String[]{"首页", "朋友", "消息", "我", "推荐", "关注"},
                new String[]{"搜索", "搜索用户、视频"},
                new String[]{"search", "et_search", "search_edit"},
                new String[]{"拍摄", "发布", "＋", "+"},
                new String[]{"手机号登录", "验证码登录", "一键登录", "登录后查看",
                        "请先登录", "同意并登录", "登录/注册"},
                "全屏视频流为 Surface/TextureView 自绘，画面文字不在控件树；"
                        + "控件树通常只能到作者/描述/点赞评论等叠加层控件。",
                "视频流靠 swipe up/down 切条、按文字点 tab（首页/消息/我）；"
                        + "搜索点右上「搜索」入口；画面内容不要编造，只报叠加层读到的文字。"));
        // v0.4.7：淘宝（v0.4.6 模拟器复测可用，补搜索适配）
        add(new Adapter("com.taobao.taobao", "淘宝",
                new String[]{"首页", "购物车", "消息", "我的淘宝", "逛逛"},
                new String[]{"搜索", "搜索宝贝、店铺", "搜索宝贝", "搜一搜"},
                new String[]{"search", "et_search", "search_edit", "search_input", "tb_search"},
                new String[]{"发布", "发闲置", "＋", "+"},
                new String[]{"手机号登录", "验证码登录", "密码登录", "一键登录",
                        "登录后查看", "请先登录", "同意并登录", "登录/注册", "淘宝账号登录"},
                "首页信息流商品卡多为自绘/RecyclerView，价格标题通常在控件树、图片内文字不在；"
                        + "商品详情多为 WebView/自绘，控件树可能只到容器层；搜索建议下拉为自绘列表。",
                "搜索流程：首页顶部搜索框（文字多为「搜索宝贝、店铺」或热词）先 click 进入搜索页，"
                        + "再 snapshot 找可输入框 input 关键词，最后 click「搜索」按钮提交；"
                        + "不要在首页搜索框直接 input（它多半是入口不是输入框）。"
                        + "按文字定位 tab（首页/购物车/消息/我的淘宝）；下单/支付/加入购物车是危险动作，执行前必须用户确认；"
                        + "价格/销量以控件树实际文字为准，图片内文字不要编造。"));
        // v0.4.11：第 13 个目标 Chrome 浏览器爬虫（通用动作目录见 BrowserSkill）
        add(new Adapter("com.android.chrome", "Chrome",
                new String[]{"New tab", "新标签页", "History", "历史记录", "Downloads", "下载内容"},
                new String[]{"Search or type URL", "搜索或输入网址", "Search Google", "搜索"},
                new String[]{"url_bar", "search_box_text", "omnibox"},
                new String[]{"New tab", "新标签页"},
                new String[]{"Sign in to Chrome", "登录 Chrome", "登录以同步",
                        "Turn on sync", "开启同步", "Welcome to Chrome", "欢迎使用 Chrome"},
                "网页内容由 Chrome 合成器自绘，不在原生控件树（Chrome 不是 WebView，"
                        + "无 innerText）；控件树只能读浏览器外壳（omnibox 当前 URL/工具栏/菜单/弹窗）。"
                        + "正文/链接 href 结构化提取走 extract 的公开抓取并标注来源，"
                        + "JS 渲染/登录态页面抓取可能与所见不同。",
                "像电脑爬虫：open_url 打开网址并判定页面（欢迎页自动点不使用账号跳过，"
                        + "绝不点登录/同步）→ extract 提取标题/链接/正文 → open_url 跳链接；"
                        + "web_search 搜索、swipe 滚动、back/forward/reload、tabs 看标签、"
                        + "表单 snapshot 找字段 input、下载/提交需确认。动作目录见 BrowserSkill.catalog。"));
        // v0.4.17 G9：补齐 12 App 其余 6 家（候选以 snapshot 为准）
        add(new Adapter("com.sankuai.meituan", "美团",
                new String[]{"首页", "视频", "消息", "我的", "外卖", "团购"},
                new String[]{"搜索", "搜索商家、商品"},
                new String[]{"search", "et_search", "search_edit"},
                new String[]{"发布", "＋", "+"},
                new String[]{"手机号登录", "验证码登录", "一键登录", "登录后查看",
                        "请先登录", "同意并登录", "登录/注册"},
                "商家/商品卡多为自绘列表，地图与活动页多为 WebView；价格以控件文字为准。",
                "按文字定位 tab；搜索先点入口再输入；下单/支付危险动作需确认；定位权限弹窗如实报告。"));
        add(new Adapter("com.jingdong.app.mall", "京东",
                new String[]{"首页", "分类", "购物车", "我的", "逛"},
                new String[]{"搜索", "搜索商品", "京东搜索"},
                new String[]{"search", "et_search", "search_edit"},
                new String[]{"发布", "＋", "+"},
                new String[]{"手机号登录", "验证码登录", "密码登录", "一键登录",
                        "登录后查看", "请先登录", "同意并登录", "登录/注册"},
                "商品详情多为 WebView/自绘；首启 PrivacyActivity 隐私页挡住时不自动同意。",
                "隐私页由用户决定同意；按文字定位 tab；搜索点入口输入提交；下单/支付需确认。"));
        add(new Adapter("com.autonavi.minimap", "高德地图",
                new String[]{"首页", "附近", "消息", "我的", "路线", "导航"},
                new String[]{"搜索", "搜索地点", "搜地点、公交、地铁"},
                new String[]{"search", "et_search", "search_edit"},
                new String[]{"发布", "＋", "+"},
                new String[]{"手机号登录", "验证码登录", "一键登录", "登录后查看",
                        "请先登录", "同意并登录", "登录/注册"},
                "地图画面为自绘 Surface，道路/标注文字不在控件树；CpuArchErrorActivity 为架构终局页。",
                "靠搜索框与叠加层控件操作，地图画面不编造；架构错误页等首帧无意义，如实归因。"));
        add(new Adapter("com.netease.cloudmusic", "网易云音乐",
                new String[]{"发现", "播客", "我的", "关注", "云村"},
                new String[]{"搜索", "搜索歌曲、歌手"},
                new String[]{"search", "et_search", "search_edit"},
                new String[]{"发布", "＋", "+"},
                new String[]{"手机号登录", "验证码登录", "一键登录", "登录后查看",
                        "请先登录", "同意并登录", "登录/注册"},
                "播放器与歌词多为自绘；控件树能到歌单/歌曲列表原生控件。",
                "按文字定位 tab；搜索点入口输入；播放靠叠加层控件，歌词读不到如实说明。"));
        add(new Adapter("com.hpbr.bosszhipin", "BOSS直聘",
                new String[]{"职位", "公司", "消息", "我的", "推荐"},
                new String[]{"搜索", "搜索职位、公司"},
                new String[]{"search", "et_search", "search_edit"},
                new String[]{"发布", "＋", "+"},
                new String[]{"手机号登录", "验证码登录", "一键登录", "登录后查看",
                        "请先登录", "同意并登录", "登录/注册", "求职者登录"},
                "职位列表原生控件为主，详情可能 WebView；注册超时多为冷启动慢而非冻结。",
                "按文字定位 tab；搜索点入口输入；投递/沟通发送类危险动作需确认，不绕登录。"));
        add(new Adapter("com.taobao.idlefish", "闲鱼",
                new String[]{"首页", "会玩", "消息", "我的", "卖闲置"},
                new String[]{"搜索", "搜索宝贝"},
                new String[]{"search", "et_search", "search_edit", "search_input"},
                new String[]{"发布", "发闲置", "＋", "+"},
                new String[]{"手机号登录", "验证码登录", "密码登录", "一键登录",
                        "登录后查看", "请先登录", "同意并登录", "登录/注册"},
                "商品卡自绘列表，图片内文字不在树；多进程抢答时以主进程页面为准。",
                "按文字定位 tab；搜索点入口输入提交；发布/下单/支付需确认。"));
        add(new Adapter("com.tencent.mm", "微信",
                new String[]{"微信", "通讯录", "发现", "我"},
                new String[]{"搜索"},
                new String[]{"search", "et_search"},
                new String[]{"发表", "＋", "+"},
                new String[]{"手机号登录", "验证码登录", "微信登录", "登录后查看",
                        "请先登录", "同意并登录", "登录/注册"},
                "聊天与朋友圈多为自绘/WebView；不绕登录/验证码/风控。",
                "只在用户已登录前提下按控件操作；发送类危险动作需确认。"));
    }

    private static void add(Adapter a) { BY_PKG.put(a.pkg, a); }

    public static Adapter forPackage(String pkg) {
        return pkg == null ? null : BY_PKG.get(pkg.trim());
    }

    public static List<Adapter> all() { return new ArrayList<>(BY_PKG.values()); }

    public static boolean isKnown(String pkg) { return forPackage(pkg) != null; }

    /**
     * 登录墙检测：任一控件文字命中强特征即返回命中的特征词，否则 null。
     * 单独一个「登录」按钮不算登录墙（很多首页都有登录入口），避免误报。
     */
    public static String detectLoginWall(String pkg, List<String> texts) {
        Adapter a = forPackage(pkg);
        if (a == null || texts == null) return null;
        for (String t : texts) {
            if (t == null) continue;
            for (String w : a.loginWallTexts) if (t.contains(w)) return w;
        }
        return null;
    }

    /** 当前页实际出现的已知 tab 文字（按适配表顺序）。 */
    public static List<String> presentTabs(String pkg, List<String> texts) {
        List<String> out = new ArrayList<>();
        Adapter a = forPackage(pkg);
        if (a == null || texts == null) return out;
        for (String tab : a.tabs)
            for (String t : texts)
                if (t != null && t.trim().equals(tab)) { out.add(tab); break; }
        return out;
    }

    /** 当前页是否出现搜索入口候选文字。 */
    public static String presentSearchEntry(String pkg, List<String> texts) {
        Adapter a = forPackage(pkg);
        if (a == null || texts == null) return null;
        // 精确匹配优先（「搜索宝贝、店铺」不要被短词「搜索」先命中）
        for (String s : a.searchTexts)
            for (String t : texts)
                if (t != null && t.trim().equals(s)) return s;
        for (String s : a.searchTexts)
            for (String t : texts)
                if (t != null && t.contains(s)) return s;
        return null;
    }

    /**
     * snapshot 后附的适配提示：登录墙优先，其次当前页可能入口。
     * 未知 App 或无可提示内容返回空串（不污染通用路径）。
     */
    public static String snapshotHint(String pkg, List<String> texts) {
        Adapter a = forPackage(pkg);
        if (a == null) return "";
        StringBuilder sb = new StringBuilder();
        String wall = detectLoginWall(pkg, texts);
        if (wall != null) {
            sb.append("\n[适配提示·").append(a.name).append("] 检测到登录墙特征「")
              .append(wall).append("」：不登录可能只能浏览到此。不要绕登录/验证码/风控，")
              .append("如实告诉用户挡在哪一步、已能控制到哪一步；可尝试返回或点已知 tab 看公开内容。");
        }
        List<String> tabs = presentTabs(pkg, texts);
        String search = presentSearchEntry(pkg, texts);
        if (!tabs.isEmpty() || search != null) {
            sb.append("\n[适配提示·").append(a.name).append("] 当前页可能入口：");
            if (!tabs.isEmpty()) sb.append("tab ").append(String.join("/", tabs));
            if (search != null) sb.append(tabs.isEmpty() ? "" : "；").append("搜索入口「").append(search).append("」");
            sb.append("（候选文字，以控件树实际编号为准）。");
        }
        return sb.toString();
    }

    /** 注入系统提示的目标 App 适配说明；未知 App 返回空串。 */
    public static String promptFor(String pkg) {
        Adapter a = forPackage(pkg);
        if (a == null) return "";
        return "目标 App 适配说明（" + a.name + " " + a.pkg + "，候选文字以控件树为准）：\n"
                + "- 已知 tab/入口：" + String.join("、", a.tabs) + "\n"
                + "- 搜索入口候选：" + String.join("、", a.searchTexts)
                + "（搜索框 id 关键词：" + String.join("、", a.searchIdHints) + "）\n"
                + "- 发布入口候选：" + String.join("、", a.publishTexts)
                + "（发布/发送类是危险动作，执行前工具会请用户确认）\n"
                + "- 登录墙特征：" + String.join("、", a.loginWallTexts)
                + "；命中即如实报告被登录墙挡住，不要绕登录/验证码/风控。\n"
                + "- 控件树不到之处：" + a.opaqueNotes + "\n"
                + "- 策略：" + a.strategy + "\n";
    }

    /** 通用搜索入口候选（无适配表时也可用）。 */
    public static final String[] GENERIC_SEARCH_TEXTS = {"搜索", "search", "搜一搜"};

    /**
     * 在控件树里找搜索入口候选节点：优先适配表文字，其次通用文字，
     * 再其次 id 含 search 的可点节点。找不到返回 null。
     */
    public static Node findSearchEntry(Node root, String pkg) {
        if (root == null) return null;
        List<Node> flat = new ArrayList<>();
        flatten(root, flat);
        java.util.Map<Node, Node> parent = parentMap(root);
        Adapter a = forPackage(pkg);
        List<String> wanted = new ArrayList<>();
        if (a != null) wanted.addAll(Arrays.asList(a.searchTexts));
        wanted.addAll(Arrays.asList(GENERIC_SEARCH_TEXTS));
        for (String w : wanted) {
            for (Node n : flat) {
                if (!n.visible) continue;
                String t = (n.text == null ? "" : n.text.trim());
                String d = (n.desc == null ? "" : n.desc.trim());
                // v0.4.9 占位 TextView：淘宝首页搜索入口是占位/热词 TextView，
                // 本身不可点、可点的是父容器。命中占位文字时返回可点祖先，
                // 否则 click 落在占位 TextView 上不跳转、搜索不闭环。
                if (t.equals(w) || d.equals(w)) return clickableAncestor(n, parent);
            }
        }
        for (String w : wanted) {
            for (Node n : flat) {
                if (!n.visible || !n.clickable) continue;
                String t = n.text == null ? "" : n.text;
                String d = n.desc == null ? "" : n.desc;
                if (t.contains(w) || d.contains(w)) return clickableAncestor(n, parent);
            }
        }
        List<String> idHints = new ArrayList<>();
        if (a != null) idHints.addAll(Arrays.asList(a.searchIdHints));
        idHints.add("search");
        for (Node n : flat) {
            if (!n.visible || n.id == null || n.id.isEmpty()) continue;
            String id = n.id.toLowerCase();
            for (String h : idHints) if (id.contains(h.toLowerCase()))
                return clickableAncestor(n, parent);
        }
        // v0.4.9 占位热词兜底：占位文字是任意热词（不含「搜索」），
        // 靠祖先 id 含 search / 祖先 desc 含搜索 识别占位 TextView，
        // 返回其可点祖先（搜索入口容器）。
        for (Node n : flat) {
            if (!n.visible || n.editable || n.clickable) continue;
            if (!"TextView".equals(n.cls)) continue;
            if ((n.text == null || n.text.trim().isEmpty())
                    && (n.desc == null || n.desc.trim().isEmpty())) continue;
            Node anc = parent.get(n);
            for (int depth = 0; anc != null && depth < 4; depth++, anc = parent.get(anc)) {
                String aid = anc.id == null ? "" : anc.id.toLowerCase();
                String adesc = anc.desc == null ? "" : anc.desc;
                if (aid.contains("search") || adesc.contains("搜索")) {
                    return clickableAncestor(n, parent);
                }
            }
        }
        return null;
    }

    /** 节点本身可点返回自身；否则向上找最近可点祖先（占位 TextView 场景）；
     *  都没有返回原节点（guest 侧 click 还会再走祖先/触摸兜底）。 */
    static Node clickableAncestor(Node n, java.util.Map<Node, Node> parent) {
        Node cur = n;
        for (int depth = 0; cur != null && depth < 6; depth++, cur = parent.get(cur)) {
            if (cur.clickable && cur.visible && cur.enabled) return cur;
        }
        return n;
    }

    static java.util.Map<Node, Node> parentMap(Node root) {
        java.util.Map<Node, Node> map = new java.util.IdentityHashMap<>();
        buildParent(root, map);
        return map;
    }

    private static void buildParent(Node n, java.util.Map<Node, Node> map) {
        for (Node c : n.children) { map.put(c, n); buildParent(c, map); }
    }

    /** 搜索提交按钮候选文字（精确优先，避免点到入口/建议词）。 */
    public static final String[] SUBMIT_TEXTS = {"搜索", "搜 索", "Search", "确定", "前往"};

    /**
     * 找搜索提交按钮（v0.4.8 淘宝搜索闭环）：可见可点、文字精确命中提交候选，
     * 且不是可输入框本身；其次 id 含 search 且文字含「搜索」的可点节点。
     * 找不到返回 null（调用方走回车键提交）。
     */
    public static Node findSubmitButton(Node root) {
        // v0.4.16：先 v2（id 优先、排除入口/伪框）；v2 无果再退旧通用
        // 精确文字（确定/前往/Search），兼容非淘宝 App 的提交按钮。
        Node v2 = SearchPrep.findSubmitV2(root);
        if (v2 != null) return v2;
        if (root == null) return null;
        List<Node> flat = new ArrayList<>();
        flatten(root, flat);
        for (String w : new String[]{"Search", "确定", "前往"}) {
            for (Node n : flat) {
                if (!n.visible || !n.clickable || n.editable) continue;
                String t = n.text == null ? "" : n.text.trim();
                String d = n.desc == null ? "" : n.desc.trim();
                if (t.equals(w) || d.equals(w)) return n;
            }
        }
        return null;
    }

    /** 搜索结果页特征（淘宝等电商：筛选/排序栏；通用：结果/相关）。 */
    public static final String[] RESULT_MARKERS = {
            "综合", "销量", "价格", "筛选", "排序", "店铺", "宝贝",
            "搜索结果", "相关搜索", "为你推荐", "全部", "最新", "最热"
    };

    public static final class SearchVerify {
        public final boolean ok;
        public final String evidence;
        /** v0.4.10：已提交但结果被环境签名拦截（淘宝 MTOP），闭环可接受但须标注。 */
        public final boolean envBlocked;
        SearchVerify(boolean ok, String ev) { this(ok, ev, false); }
        SearchVerify(boolean ok, String ev, boolean env) {
            this.ok = ok; evidence = ev; envBlocked = env;
        }
    }

    /** MTOP/签名环境拦截特征（淘宝搜索提交后签名校验失败页）。 */
    public static final String[] MTOP_MARKERS = {
            "MTOP", "mtop", "签名", "sign", "哎呀", "系统繁忙", "网络异常",
            "请求失败", "服务异常", "环境异常", "风控"
    };

    public static String detectMtopBlock(List<String> texts) {
        if (texts == null) return null;
        boolean mtop = false; String hit = null;
        for (String t : texts) {
            if (t == null) continue;
            if (t.contains("MTOP") || t.contains("mtop")) mtop = true;
            for (String m : MTOP_MARKERS) if (t.contains(m)) hit = m;
        }
        // 单独「网络异常」太泛，须与 MTOP/签名同现才判签名环境拦截
        if (mtop) return "MTOP";
        for (String t : texts) {
            if (t != null && t.contains("签名")
                    && (t.contains("失败") || t.contains("异常") || t.contains("错误"))) {
                return "签名";
            }
        }
        return null;
    }

    /**
     * 搜索闭环验证（v0.4.8）：提交后控件树里关键词出现（结果标题/搜索框回显）
     * 或结果页特征出现 ≥2 个，即判搜索已闭环；只有搜索框回显关键词但无结果
     * 特征判未闭环（可能还在搜索页/建议下拉）。证据文本供报告引用，不口头承诺。
     */
    public static SearchVerify verifySearchResults(Node root, String keyword) {
        if (root == null) return new SearchVerify(false, "提交后读不到控件树");
        List<String> texts = root.collectTexts();
        boolean keywordHit = false;
        if (keyword != null && !keyword.isEmpty()) {
            for (String t : texts) if (t.contains(keyword)) { keywordHit = true; break; }
        }
        List<String> markers = new ArrayList<>();
        for (String m : RESULT_MARKERS) {
            for (String t : texts) if (t.trim().equals(m)) { markers.add(m); break; }
        }
        String mtop = detectMtopBlock(texts);
        if (mtop != null && (keywordHit || markers.size() >= 1)) {
            return new SearchVerify(true, "搜索已提交到结果请求，但被 " + mtop
                    + " 签名/环境拦截（模拟器/容器环境可接受标注，非搜索流程未闭环；"
                    + "真机或登录后重试可证伪）", true);
        }
        if (keywordHit && markers.size() >= 2) {
            return new SearchVerify(true, "关键词「" + keyword + "」出现在结果页，特征 "
                    + String.join("/", markers));
        }
        if (markers.size() >= 3) {
            return new SearchVerify(true, "结果页特征 " + String.join("/", markers)
                    + "（关键词未直接出现在控件文字，标题可能自绘）");
        }
        if (keywordHit) {
            return new SearchVerify(false, "只有关键词回显、结果特征不足（"
                    + String.join("/", markers) + "），可能仍在搜索页/建议下拉，未闭环");
        }
        return new SearchVerify(false, "关键词与结果特征均未出现（特征 "
                + String.join("/", markers) + "），搜索未闭环");
    }

    /** 输入后验证：可输入控件文字是否已含关键词（setText 回显证据）。 */
    public static boolean editableContains(Node root, String keyword) {
        // v0.4.16 v2：只认真输入框或 searchEdit 伪框，任意 id 含 edit
        // 的按钮不再假回显。
        return SearchPrep.editableContainsV2(root, keyword);
    }

    /**
     * 找搜索 EditText（v0.4.10 评分选优）：旧版取第一个 editable，
     * 淘宝搜索页可能先命中隐藏/小尺寸/非搜索输入框。评分：EditText 类、
     * id 含 search、desc/hint 含搜索、宽度大、bounds 在上半屏。
     */
    public static Node findEditable(Node root) {
        // v0.4.16 v2：真 EditText 分层恒优先于伪输入框（修 v0.4.15
        // 伪框 13 分压真框 11 分、真点进编辑态后永远选不回真框）；
        // bounds 全 0 伪框可识别；密码/验证码框排除。
        return SearchPrep.findEditableV2(root);
    }

    /**
     * 找搜索占位节点本身（v0.4.10 真点用）：占位/热词 TextView，
     * performClick 祖先不跳转时对占位中心真点触摸。无则 null。
     */
    public static Node findSearchPlaceholder(Node root, String pkg) {
        if (root == null) return null;
        List<Node> flat = new ArrayList<>();
        flatten(root, flat);
        java.util.Map<Node, Node> parent = parentMap(root);
        Adapter a = forPackage(pkg);
        List<String> wanted = new ArrayList<>();
        if (a != null) wanted.addAll(Arrays.asList(a.searchTexts));
        wanted.addAll(Arrays.asList(GENERIC_SEARCH_TEXTS));
        for (String w : wanted) {
            for (Node n : flat) {
                if (!n.visible || n.editable) continue;
                String t = n.text == null ? "" : n.text.trim();
                String d = n.desc == null ? "" : n.desc.trim();
                if (t.equals(w) || d.equals(w)) return n;
            }
        }
        for (Node n : flat) {
            if (!n.visible || n.editable || n.clickable) continue;
            if (!"TextView".equals(n.cls)) continue;
            if ((n.text == null || n.text.trim().isEmpty())
                    && (n.desc == null || n.desc.trim().isEmpty())) continue;
            Node anc = parent.get(n);
            for (int depth = 0; anc != null && depth < 4; depth++, anc = parent.get(anc)) {
                String aid = anc.id == null ? "" : anc.id.toLowerCase();
                String adesc = anc.desc == null ? "" : anc.desc;
                if (aid.contains("search") || adesc.contains("搜索")) return n;
            }
        }
        return null;
    }

    private static void flatten(Node n, List<Node> out) {
        out.add(n);
        for (Node c : n.children) flatten(c, out);
    }
}
