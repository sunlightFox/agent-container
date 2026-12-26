package com.lucian.agentcontainer.harness;

/** 模型接口地址归一化（纯逻辑）：v0.3 存的 baseUrl 含 /v1，Koog 需要 baseUrl + v1/chat/completions。 */
public final class ModelUrl {
    private ModelUrl() {}
    public static String[] normalizeBase(String url) {
        String u = url == null ? "" : url.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (u.endsWith("/chat/completions")) u = u.substring(0, u.length() - "/chat/completions".length());
        if (u.endsWith("/v1")) u = u.substring(0, u.length() - 3);
        if (u.isEmpty()) u = "https://api.openai.com";
        return new String[]{u, "v1/chat/completions"};
    }
}
