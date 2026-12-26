package com.lucian.agentcontainer.harness;

/**
 * 桌面外观跟随本机纯逻辑（v0.4.11，无 Android 依赖 JVM 可测）。
 *
 * 更正口径：取消自动镜像全部 App——外观只跟随本机（壁纸/深浅色/
 * 图标网格列数/Dock/搜索栏/状态栏与导航栏配色），App 必须用户勾选
 * 多选才引用克隆进容器，未选不进；也可文件装入。Agent 常驻桌面。
 * 本类只算外观参数，壁纸 Drawable/系统栏着色由 MainActivity 落地。
 */
public final class DesktopLook {
    private DesktopLook() {}

    /** Android Configuration.UI_MODE_NIGHT_MASK=0x30, UI_MODE_NIGHT_YES=0x20。 */
    public static boolean isDark(int uiMode) {
        return (uiMode & 0x30) == 0x20;
    }

    /** 图标网格列数按屏宽 dp 跟随常见启动器：<360→4，360-599→4/5，≥600→6。 */
    public static int gridColumns(int widthDp) {
        if (widthDp >= 720) return 6;
        if (widthDp >= 480) return 5;
        return 4;
    }

    public static final class Palette {
        public final boolean dark;
        public final int shadeArgb;      // 壁纸上遮罩
        public final int dockArgb;       // Dock 背景
        public final int searchArgb;     // 搜索栏背景
        public final int textArgb;       // 主文字
        public final int subTextArgb;    // 次文字
        public final int gestureArgb;    // 手势条
        public final boolean lightStatusBar; // 状态栏图标是否深色（浅底时）
        Palette(boolean dark, int shade, int dock, int search, int text, int sub,
                int gesture, boolean lightStatus) {
            this.dark = dark; this.shadeArgb = shade; this.dockArgb = dock;
            this.searchArgb = search; this.textArgb = text; this.subTextArgb = sub;
            this.gestureArgb = gesture; this.lightStatusBar = lightStatus;
        }
    }

    public static Palette palette(boolean dark) {
        if (dark) {
            return new Palette(true,
                    argb(70, 0, 0, 0), argb(90, 30, 30, 34), argb(110, 40, 40, 46),
                    argb(255, 255, 255, 255), argb(200, 255, 255, 255),
                    argb(210, 255, 255, 255), false);
        }
        return new Palette(false,
                argb(26, 255, 255, 255), argb(120, 255, 255, 255), argb(150, 255, 255, 255),
                argb(255, 255, 255, 255), argb(215, 255, 255, 255),
                argb(210, 255, 255, 255), false);
    }

    static int argb(int a, int r, int g, int b) {
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /** 桌面搜索过滤：名称或包名包含关键词（忽略大小写），空词全显。 */
    public static boolean matchesSearch(String label, String pkg, String query) {
        if (query == null || query.trim().isEmpty()) return true;
        String q = query.trim().toLowerCase();
        return (label != null && label.toLowerCase().contains(q))
                || (pkg != null && pkg.toLowerCase().contains(q));
    }
}
