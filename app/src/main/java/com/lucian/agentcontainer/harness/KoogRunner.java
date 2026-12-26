package com.lucian.agentcontainer.harness;

import ai.koog.agents.core.agent.AIAgent;
import ai.koog.agents.core.tools.ToolRegistry;
import ai.koog.agents.features.eventHandler.feature.EventHandler;
import ai.koog.http.client.okhttp.OkHttpKoogHttpClient;
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings;
import ai.koog.prompt.executor.clients.openai.OpenAILLMClient;
import ai.koog.prompt.executor.llms.MultiLLMPromptExecutor;
import ai.koog.prompt.llm.LLMCapability;
import ai.koog.prompt.llm.LLMProvider;
import ai.koog.prompt.llm.LLModel;
import android.content.Context;
import com.lucian.agentcontainer.AppLog;
import com.lucian.agentcontainer.GuestApps;
import java.util.ArrayList;
import java.util.List;

/**
 * Koog 1.5.0（JetBrains，Apache-2.0）驱动的 Agent 循环：Java API 组装 AIAgent，
 * 工具注册表按技能白名单过滤，EventHandler 汇报工具/LLM 事件。
 * 模型走 OpenAI 格式 /chat/completions（OpenAILLMClient + OkHttp 传输），
 * 多模型 profile 切换、Key 加密存本机（ModelProfiles）。
 */
public final class KoogRunner {
    public interface Listener {
        void onEvent(String text);
        void onDone(String finalText, String error);
    }

    public static String[] normalizeBase(String url) { return ModelUrl.normalizeBase(url); }

    public static String systemPrompt(Context ctx, Store store, long sessionId, String targetPkg, List<String> history) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是容器内的手机 Agent 助手。你通过工具操作容器里安装的 App（读控件树，不识屏），")
          .append("也能用文件工作区、联网搜索、受限脚本、记忆、清单、定时等工具做通用任务。\n")
          .append("规则：操作 App 前先 guest_snapshot 看清当前页面；一步一动作，动作后重新读控件树确认结果；")
          .append("找不到控件先滑动或 guest_catalog 找页面；危险动作（发送/支付/删除/发布/授权）工具会先请用户确认，被拒就停下说明；")
          .append("结论要有工具结果依据，搜索结论引用来源链接；做不到就如实说，不要编造已完成。")
          .append(com.lucian.agentcontainer.agent.GuestHeal.PROMPT_RULES)
          .append("最终回复用简洁中文 Markdown。\n");
        if (targetPkg != null && !targetPkg.isEmpty()) {
            sb.append("当前目标 App：").append(GuestApps.label(ctx, targetPkg)).append("（").append(targetPkg).append("）\n");
            sb.append(AppAdapters.promptFor(targetPkg)); // v0.4.5 专属适配说明（未知 App 为空）
        }
        List<String[]> memories = store.memories();
        if (!memories.isEmpty()) {
            sb.append("跨会话记忆：\n");
            for (String[] m : memories) sb.append("- ").append(m[1]).append('\n');
        }
        for (Store.Skill sk : store.skills()) if (sk.enabled) {
            sb.append("技能「").append(sk.name).append("」：").append(sk.prompt).append('\n');
        }
        List<Store.Todo> todos = store.todos(sessionId);
        if (!todos.isEmpty()) {
            sb.append("本会话任务清单：\n");
            for (Store.Todo t : todos) sb.append(t.done ? "☑ " : "☐ ").append(t.text).append('\n');
        }
        if (history != null && !history.isEmpty()) {
            sb.append("本会话历史（已压缩）：\n").append(SessionLogic.compressHistory(history, 6000)).append('\n');
        }
        return sb.toString();
    }

    /** 技能白名单：任一启用技能声明了 tools 时，只注册其并集类别；全空则全开。 */
    public static List<Object> toolSets(HarnessTools.Env env, Store store) {
        java.util.Set<String> allow = new java.util.HashSet<>();
        boolean restricted = false;
        for (Store.Skill sk : store.skills()) if (sk.enabled && sk.tools != null && !sk.tools.trim().isEmpty()) {
            restricted = true;
            for (String t : sk.tools.split(",")) allow.add(t.trim());
        }
        List<Object> sets = new ArrayList<>();
        if (!restricted || allow.contains("guest")) sets.add(new HarnessTools.GuestTools(env));
        if (!restricted || allow.contains("file")) sets.add(new HarnessTools.FileTools(env));
        if (!restricted || allow.contains("web") || allow.contains("mcp")) sets.add(new HarnessTools.WebToolSet(env));
        if (!restricted || allow.contains("script") || allow.contains("memory")
                || allow.contains("todo") || allow.contains("schedule")) sets.add(new HarnessTools.MiscTools(env));
        return sets;
    }

    public static void run(Context ctx, HarnessTools.Env env, ModelProfiles.Profile profile,
                           String userInput, List<String> history, Listener listener) {
        try {
            String[] base = normalizeBase(profile.baseUrl);
            OpenAIClientSettings settings = new OpenAIClientSettings(
                    base[0], new ai.koog.prompt.executor.clients.ConnectionTimeoutConfig(),
                    base[1], "v1/responses", "v1/embeddings", "v1/moderations", "v1/models");
            OpenAILLMClient client = new OpenAILLMClient(env.profiles.apiKey(profile), settings,
                    new OkHttpKoogHttpClient.Factory());
            MultiLLMPromptExecutor executor = new MultiLLMPromptExecutor(client);
            List<LLMCapability> caps = new ArrayList<>();
            caps.add(LLMCapability.Completion.INSTANCE);
            caps.add(LLMCapability.Temperature.INSTANCE);
            caps.add(LLMCapability.Tools.INSTANCE);
            caps.add(LLMCapability.OpenAIEndpoint.Completions.INSTANCE);
            caps.add(LLMCapability.Vision.Image.INSTANCE);
            LLModel model = new LLModel(LLMProvider.OpenAI.INSTANCE, profile.model, caps, 128000L);
            ai.koog.agents.core.tools.ToolRegistryBuilder reg = ToolRegistry.builder();
            for (Object set : toolSets(env, env.store))
                reg.tools((ai.koog.agents.core.tools.reflect.ToolSet) set);
            AIAgent<String, String> agent = AIAgent.builder()
                    .promptExecutor(executor)
                    .llmModel(model)
                    .systemPrompt(systemPrompt(ctx, env.store, env.sessionId, env.targetPkg, history))
                    .toolRegistry(reg.build())
                    .temperature(0.2)
                    .maxIterations(40)
                    .install(EventHandler.Feature, cfg -> {
                        cfg.onToolCallStarting(c -> listener.onEvent("调用工具 " + c.getToolName()));
                        cfg.onLLMCallStarting(c -> listener.onEvent("模型思考中…"));
                    })
                    .build();
            String result = agent.run(userInput);
            listener.onDone(result == null ? "" : result, null);
        } catch (Throwable t) {
            AppLog.log("Koog 运行失败：" + t);
            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
            listener.onDone(null, msg);
        }
    }
}
