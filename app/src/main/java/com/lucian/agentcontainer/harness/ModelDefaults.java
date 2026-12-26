package com.lucian.agentcontainer.harness;

/**
 * 模型配置预设（v0.4.2，纯逻辑 JVM 可测）。
 * 预设只有接口地址 + 模型名；Key 永远留空，由用户本人在 App 内填写，
 * 不写进代码/源码/APK/日志。
 *
 * 填充规则（已有配置不覆盖）：
 * - 字段为空（null/空白）→ 填预设；
 * - 字段是 v0.4 及以前的出厂默认值（api.openai.com / gpt-4o-mini）且没填 Key
 *   → 视为从未配置过（旧版首次启动会自动生成这样一条 profile），填预设；
 * - 地址是 v0.4.1 旧预设且没填 Key → 自动换 v0.4.2 新预设地址；
 *   已填 Key 时即使是旧预设地址也保留（用户可能已在用）；
 * - 其余情况（用户填过地址/模型，或已填 Key）→ 原样保留，绝不覆盖。
 */
public final class ModelDefaults {
    private ModelDefaults() {}

    public static final String DEFAULT_BASE_URL =
            "https://token-plan.maas.qianwenaiapi.com/compatible-mode/v1";
    public static final String DEFAULT_MODEL = "deepseek-v4.1-flash";

    // v0.4 及以前的出厂默认值，仅用于识别「从未配置」
    static final String LEGACY_BASE_URL = "https://api.openai.com/v1";
    // v0.4.1 旧预设地址，仅用于迁移判定：无 Key 时自动换新预设
    static final String PREV_PRESET_BASE_URL =
            "https://cn-beijing.maas.qianwenaiapi.com/compatible-mode/v1";
    static final String LEGACY_MODEL = "gpt-4o-mini";

    /** 返回填好预设的 {baseUrl, model}；hasKey=true 时已填字段一律保留。 */
    public static String[] apply(String baseUrl, String model, boolean hasKey) {
        return new String[]{fillBaseUrl(baseUrl, hasKey), fillModel(model, hasKey)};
    }

    public static String fillBaseUrl(String baseUrl, boolean hasKey) {
        String u = baseUrl == null ? "" : baseUrl.trim();
        if (u.isEmpty()) return DEFAULT_BASE_URL;
        if (!hasKey && (isLegacyBaseUrl(u) || isPrevPresetBaseUrl(u))) return DEFAULT_BASE_URL;
        return u;
    }

    public static String fillModel(String model, boolean hasKey) {
        String m = model == null ? "" : model.trim();
        if (m.isEmpty()) return DEFAULT_MODEL;
        if (!hasKey && LEGACY_MODEL.equals(m)) return DEFAULT_MODEL;
        return m;
    }

    private static boolean isLegacyBaseUrl(String u) {
        return LEGACY_BASE_URL.equals(stripTrailingSlash(u))
                || "https://api.openai.com".equals(stripTrailingSlash(u));
    }

    private static boolean isPrevPresetBaseUrl(String u) {
        return PREV_PRESET_BASE_URL.equals(stripTrailingSlash(u));
    }

    private static String stripTrailingSlash(String u) {
        String s = u;
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }
}
