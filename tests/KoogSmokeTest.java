import ai.koog.agents.core.agent.AIAgent;
import ai.koog.agents.core.tools.ToolRegistry;
import ai.koog.http.client.okhttp.OkHttpKoogHttpClient;
import ai.koog.prompt.executor.clients.ConnectionTimeoutConfig;
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings;
import ai.koog.prompt.executor.clients.openai.OpenAILLMClient;
import ai.koog.prompt.executor.llms.MultiLLMPromptExecutor;
import ai.koog.prompt.llm.LLMCapability;
import ai.koog.prompt.llm.LLMProvider;
import ai.koog.prompt.llm.LLModel;
import ai.koog.utils.io.Coroutines_jvmKt;
import java.util.*;
import java.util.concurrent.*;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlinx.coroutines.Dispatchers;

/**
 * v0.4.3 防回归冒烟：模拟 Android 类路径（utils-android 变体、无 utils-jvm，
 * 只有 app 内兼容垫片 Coroutines_jvmKt），实际加载 Koog 入口并执行
 * OkHttpKoogHttpClient.get 的引用链（v0.4.2 真机 NoClassDefFoundError 处）。
 * 不用真 Key、不连真接口：请求打本地拒绝端口，只断言失败原因是网络而非缺类。
 */
public class KoogSmokeTest {
    static int passed = 0, failed = 0;
    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    public static void main(String[] args) throws Exception {
        // 垫片方法本身
        check("shim returns Dispatchers.IO",
                Coroutines_jvmKt.getSuitableForIO(Dispatchers.INSTANCE) == Dispatchers.getIO());
        boolean npe = false;
        try { Coroutines_jvmKt.getSuitableForIO(null); } catch (NullPointerException e) { npe = true; }
        check("shim null check", npe);

        // Koog 入口类可加载（agent 循环相关）
        for (String cn : new String[]{
                "ai.koog.agents.core.agent.AIAgent",
                "ai.koog.agents.core.tools.ToolRegistry",
                "ai.koog.prompt.executor.clients.openai.OpenAILLMClient",
                "ai.koog.http.client.okhttp.OkHttpKoogHttpClient",
                "ai.koog.utils.io.Coroutines_jvmKt",
                "ai.koog.utils.io.Coroutines_androidKt"}) {
            boolean ok = true;
            try { Class.forName(cn); } catch (Throwable t) { ok = false; System.out.println("  load fail " + cn + ": " + t); }
            check("load " + cn, ok);
        }

        // 按 KoogRunner 同样方式组装 AIAgent（假 Key，不运行模型）
        OpenAIClientSettings settings = new OpenAIClientSettings(
                "http://127.0.0.1:9/compatible-mode", new ConnectionTimeoutConfig(),
                "v1/chat/completions", "v1/responses", "v1/embeddings", "v1/moderations", "v1/models");
        OpenAILLMClient client = new OpenAILLMClient("fake-key-for-smoke", settings,
                new OkHttpKoogHttpClient.Factory());
        List<LLMCapability> caps = Arrays.asList(
                LLMCapability.Completion.INSTANCE, LLMCapability.Tools.INSTANCE,
                LLMCapability.OpenAIEndpoint.Completions.INSTANCE);
        AIAgent<String, String> agent = AIAgent.builder()
                .promptExecutor(new MultiLLMPromptExecutor(client))
                .llmModel(new LLModel(LLMProvider.OpenAI.INSTANCE, "deepseek-v4.1-flash", caps, 128000L))
                .systemPrompt("smoke")
                .toolRegistry(ToolRegistry.builder().build())
                .maxIterations(2)
                .build();
        check("AIAgent builds with okhttp transport", agent != null);

        // 实际执行 get() 引用链：第一步就是 Coroutines_jvmKt.getSuitableForIO
        OkHttpKoogHttpClient http = new OkHttpKoogHttpClient.Factory().create(
                "smoke", "http://127.0.0.1:9", Collections.emptyMap(), Collections.emptyMap(),
                2000L, 2000L, 2000L, kotlinx.serialization.json.Json.Default);
        CountDownLatch latch = new CountDownLatch(1);
        Object[] outcome = new Object[1];
        Continuation<Object> cont = new Continuation<Object>() {
            public CoroutineContext getContext() { return EmptyCoroutineContext.INSTANCE; }
            public void resumeWith(Object result) { outcome[0] = result; latch.countDown(); }
        };
        Throwable syncError = null;
        try {
            Object r = http.get("v1/models",
                    kotlin.jvm.internal.Reflection.getOrCreateKotlinClass(String.class),
                    Collections.emptyMap(), Collections.emptyMap(), cont);
            if (r != kotlin.coroutines.intrinsics.IntrinsicsKt.getCOROUTINE_SUSPENDED()) {
                outcome[0] = r; latch.countDown();
            }
        } catch (Throwable t) { syncError = t; latch.countDown(); }
        boolean done = latch.await(20, TimeUnit.SECONDS);
        check("okhttp get completes (network refusal)", done);
        Throwable failure = syncError;
        if (failure == null && outcome[0] != null
                && outcome[0].getClass().getName().equals("kotlin.Result$Failure")) {
            failure = (Throwable) outcome[0].getClass().getField("exception").get(outcome[0]);
        }
        System.out.println("  get outcome failure: " + failure);
        check("no LinkageError in reference chain",
                !(failure instanceof LinkageError));
        check("failure is network-level, not missing class",
                failure == null || failure instanceof java.io.IOException
                        || String.valueOf(failure).contains("127.0.0.1")
                        || String.valueOf(failure).toLowerCase().contains("connect"));

        System.out.println("KoogSmokeTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
