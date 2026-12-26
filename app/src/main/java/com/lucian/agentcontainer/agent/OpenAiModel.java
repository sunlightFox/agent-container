package com.lucian.agentcontainer.agent;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** OpenAI 格式接口客户端（/chat/completions），兼容各类中转/自建服务。Key 只进 Authorization 头，不写日志。 */
public final class OpenAiModel implements AgentLoop.Model {
    private final String baseUrl;
    private final String apiKey;
    private final String model;

    public OpenAiModel(String baseUrl, String apiKey, String model) {
        this.baseUrl = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = model == null ? "" : model.trim();
    }

    public String endpoint() {
        if (baseUrl.endsWith("/chat/completions")) return baseUrl;
        return baseUrl + "/chat/completions";
    }

    @Override public String plan(String prompt) throws Exception {
        if (baseUrl.isEmpty()) throw new IllegalStateException("未配置接口地址，请先在 Agent 配置里填写");
        if (apiKey.isEmpty()) throw new IllegalStateException("未配置 API Key，请先在 Agent 配置里填写（无 Key 时可用本地演示打开目标 App，但不冒充模型规划）");
        if (model.isEmpty()) throw new IllegalStateException("未配置模型名");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("temperature", 0.1);
        List<Object> messages = new ArrayList<>();
        Map<String, Object> sys = new LinkedHashMap<>();
        sys.put("role", "system");
        sys.put("content", "你是容器内自动化 Agent，只输出一个 JSON 动作对象。");
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("role", "user");
        user.put("content", prompt);
        messages.add(sys); messages.add(user);
        body.put("messages", messages);
        String resp = post(endpoint(), Json.write(body));
        Map<String, Object> parsed = Json.castMap(Json.parse(resp));
        Object choices = parsed.get("choices");
        if (choices instanceof List && !((List<?>) choices).isEmpty()) {
            Object first = ((List<?>) choices).get(0);
            if (first instanceof Map) {
                Object msg = Json.castMap(first).get("message");
                if (msg instanceof Map) {
                    Object content = Json.castMap(msg).get("content");
                    if (content != null) return String.valueOf(content);
                }
                Object text = Json.castMap(first).get("text");
                if (text != null) return String.valueOf(text);
            }
        }
        Object err = parsed.get("error");
        throw new IllegalStateException("模型接口返回异常：" + Node.clip(String.valueOf(err == null ? resp : err), 300));
    }

    /** 纯聊天直连（Koog 失败兜底用，不走工具）：system + 历史 + 本轮输入。 */
    public String chat(String system, java.util.List<String> history, String userInput) throws Exception {
        if (baseUrl.isEmpty()) throw new IllegalStateException("未配置接口地址");
        if (apiKey.isEmpty()) throw new IllegalStateException("未配置 API Key");
        if (model.isEmpty()) throw new IllegalStateException("未配置模型名");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("temperature", 0.2);
        List<Object> messages = new ArrayList<>();
        Map<String, Object> sys = new LinkedHashMap<>();
        sys.put("role", "system");
        sys.put("content", system == null || system.isEmpty()
                ? "你是容器内的手机 Agent 助手，用简洁中文 Markdown 回复。" : system);
        messages.add(sys);
        if (history != null) for (String h : history) {
            int i = h.indexOf(": ");
            if (i <= 0) continue;
            String role = h.substring(0, i);
            if (!role.equals("user") && !role.equals("assistant")) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", role);
            m.put("content", h.substring(i + 2));
            messages.add(m);
        }
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("role", "user");
        user.put("content", userInput);
        messages.add(user);
        body.put("messages", messages);
        String resp = post(endpoint(), Json.write(body));
        Map<String, Object> parsed = Json.castMap(Json.parse(resp));
        Object choices = parsed.get("choices");
        if (choices instanceof List && !((List<?>) choices).isEmpty()) {
            Object first = ((List<?>) choices).get(0);
            if (first instanceof Map) {
                Object msg = Json.castMap(first).get("message");
                if (msg instanceof Map) {
                    Object content = Json.castMap(msg).get("content");
                    if (content != null) return String.valueOf(content);
                }
            }
        }
        Object err = parsed.get("error");
        throw new IllegalStateException("模型接口返回异常：" + Node.clip(String.valueOf(err == null ? resp : err), 300));
    }

    /** 测试连接：发一条极短请求，返回成功说明或抛异常（不含 Key）。 */
    public String testConnection() throws Exception {
        String out = plan("只回复 JSON：{\"action\":\"finish\",\"summary\":\"连接正常\"}");
        Action a = Action.parse(out);
        return "连接正常，模型返回动作 " + a.type;
    }

    private String post(String url, String json) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(90000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Authorization", "Bearer " + apiKey);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(json.getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (in != null) {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
            }
        }
        if (code < 200 || code >= 300) {
            throw new IllegalStateException("接口 HTTP " + code + "：" + Node.clip(sb.toString(), 300));
        }
        return sb.toString();
    }
}
