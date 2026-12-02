package com.example.ragbot.agent.engine;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.ExceedMaxItersEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.model.Model;
import io.agentscope.core.state.JsonFileAgentStateStore;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * AgentScope Harness Agent 引擎
 * - HarnessAgent（企业级：Workspace + 记忆 + 会话持久化 + 子智能体 + 压缩 + Plan Mode）
 * - 动态注册工具
 * - 按 sessionId/userId 隔离状态
 * - 模型读「模型配置」页面的用户默认 CHAT 模型（ai_models 表），回退 .env 默认值
 */
@Component
public class AgentScopeEngine {

    private static final Logger log = LoggerFactory.getLogger(AgentScopeEngine.class);

    private final com.example.ragbot.agent.config.AgentProperties properties;
    private final ToolKitFactory toolKitFactory;
    private final com.example.ragbot.repository.AiModelRepository modelRepository;

    @Value("${spring.ai.openai.base-url:https://api.openai.com}") private String defaultBaseUrl;
    @Value("${spring.ai.openai.api-key:}") private String defaultApiKey;
    @Value("${spring.ai.openai.chat.options.model:gpt-4o-mini}") private String defaultChatModel;

    /**
     * 每个 (userId, sessionId) 对应一个 agent 实例。
     * 用 accessOrder=true 的 LinkedHashMap 做真正的 LRU 淘汰，避免会话多了内存只涨不降。
     */
    private final Map<String, HarnessAgent> agentCache = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, HarnessAgent> eldest) {
                    int limit = properties == null ? 50 : Math.max(4, properties.getMaxCachedAgents());
                    if (size() > limit) {
                        closeQuietly(eldest.getValue());
                        return true;
                    }
                    return false;
                }
            });

    public AgentScopeEngine(com.example.ragbot.agent.config.AgentProperties properties,
                            ToolKitFactory toolKitFactory,
                            com.example.ragbot.repository.AiModelRepository modelRepository) {
        this.properties = properties;
        this.toolKitFactory = toolKitFactory;
        this.modelRepository = modelRepository;
    }

    /**
     * 执行一轮对话（阻塞式，返回最终消息）
     */
    public AgentRunResult call(String sessionId, String userId, String message) {
        HarnessAgent agent = getOrCreateAgent(userId, sessionId);
        RuntimeContext ctx = RuntimeContext.builder()
                .sessionId(sessionId)
                .userId(userId != null ? userId : "anonymous")
                .build();
        try {
            Msg result = agent.call(List.of(new UserMessage(message)), ctx).block();
            return new AgentRunResult(result != null ? result.getTextContent() : "", null, sessionId);
        } catch (Exception e) {
            log.error("Agent call failed for session {}", sessionId, e);
            return new AgentRunResult("", e.getMessage(), sessionId);
        }
    }

    /**
     * 流式执行一轮对话。
     * <p>输出统一成 {@link AgentStreamEvent}，让上层（SSE）不必关心 AgentScope 的事件类型：
     * thinking 思考增量、delta 正文增量、tool_call/tool_args/tool_result/tool_end 工具过程、notice 提示。
     * <p>注意：模型若既推 delta 又在 AgentResultEvent 里给出完整结果，这里只发一次，避免回答重复两遍。
     */
    public Flux<AgentStreamEvent> streamCall(String sessionId, String userId, String message) {
        HarnessAgent agent = getOrCreateAgent(userId, sessionId);
        RuntimeContext ctx = RuntimeContext.builder()
                .sessionId(sessionId)
                .userId(userId != null ? userId : "anonymous")
                .build();

        AtomicBoolean textStreamed = new AtomicBoolean(false);

        return agent.streamEvents(new UserMessage(message), ctx)
                .concatMap(event -> {
                    List<AgentStreamEvent> out = new ArrayList<>(1);
                    mapEvent(event, textStreamed, out);
                    return Flux.fromIterable(out);
                })
                .doOnError(e -> log.error("Agent stream failed for session {}", sessionId, e))
                .onErrorResume(e -> Flux.error(
                        new RuntimeException(readableError(e), e)));
    }

    private void mapEvent(AgentEvent event, AtomicBoolean textStreamed, List<AgentStreamEvent> out) {
        if (event instanceof TextBlockDeltaEvent e) {
            String delta = e.getDelta();
            if (delta != null && !delta.isEmpty()) {
                textStreamed.set(true);
                out.add(AgentStreamEvent.delta(delta));
            }
            return;
        }
        if (event instanceof ThinkingBlockDeltaEvent e) {
            String delta = e.getDelta();
            if (delta != null && !delta.isEmpty()) out.add(AgentStreamEvent.thinking(delta));
            return;
        }
        if (event instanceof ToolCallStartEvent e) {
            out.add(AgentStreamEvent.tool("tool_call", e.getToolCallId(), e.getToolCallName(), null));
            return;
        }
        if (event instanceof ToolCallDeltaEvent e) {
            String delta = e.getDelta();
            if (delta != null && !delta.isEmpty()) {
                out.add(AgentStreamEvent.tool("tool_args", e.getToolCallId(), e.getToolCallName(), delta));
            }
            return;
        }
        if (event instanceof ToolResultTextDeltaEvent e) {
            String delta = e.getDelta();
            if (delta != null && !delta.isEmpty()) {
                out.add(AgentStreamEvent.tool("tool_result", e.getToolCallId(), e.getToolCallName(), delta));
            }
            return;
        }
        if (event instanceof ToolResultEndEvent e) {
            String state = e.getState() == null ? "SUCCESS" : e.getState().name();
            out.add(AgentStreamEvent.toolEnd(e.getToolCallId(), e.getToolCallName(), state));
            return;
        }
        if (event instanceof ExceedMaxItersEvent e) {
            out.add(AgentStreamEvent.notice("已达到单轮最大迭代次数（" + e.getMaxIters()
                    + "），任务可能未完成。可以把问题拆小一些再试。"));
            return;
        }
        if (event instanceof AgentResultEvent e) {
            // 没有任何正文增量时（部分模型只返回最终结果）才补发，否则会重复
            if (!textStreamed.get()) {
                Msg msg = e.getResult();
                String text = msg != null ? msg.getTextContent() : null;
                if (text != null && !text.isBlank()) {
                    textStreamed.set(true);
                    out.add(AgentStreamEvent.delta(text));
                }
            }
        }
    }

    private String readableError(Throwable e) {
        Throwable cur = e;
        while (cur != null) {
            String msg = cur.getMessage();
            if (msg != null && !msg.isBlank()) return msg;
            cur = cur.getCause();
        }
        return e.getClass().getSimpleName();
    }

    private static void closeQuietly(HarnessAgent agent) {
        try {
            if (agent != null) agent.close();
        } catch (Exception ignored) {
            // 释放失败不影响主流程
        }
    }

    /**
     * 获取或创建 HarnessAgent（按 userId+sessionId 缓存，LRU 淘汰）
     */
    private HarnessAgent getOrCreateAgent(String userId, String sessionId) {
        String cacheKey = (userId == null ? "anonymous" : userId) + ":" + sessionId;
        return agentCache.computeIfAbsent(cacheKey, k -> {
            try {
                return buildAgent(userId);
            } catch (Exception e) {
                log.error("Failed to build agent for {}", cacheKey, e);
                throw new RuntimeException("Agent 初始化失败: " + e.getMessage(), e);
            }
        });
    }

    private HarnessAgent buildAgent(String userId) {
        Model model = buildModel(userId);

        HarnessAgent.Builder builder = HarnessAgent.builder()
                .name("rag-bot-agent")
                .sysPrompt(properties.getSysPrompt())
                .model(model)
                .toolkit(toolKitFactory.createToolkit(userId))
                .workspace(Paths.get(properties.getWorkspacePath()))
                .stateStore(new JsonFileAgentStateStore(
                        Paths.get(properties.getStateStorePath())))
                .maxIters(properties.getMaxIters())
                // Harness 内置的 web_search 只读 System.getenv("TAVILY_API_KEY")，
                // 而 .env 是通过 EnvironmentPostProcessor 注入 Spring Environment 的，
                // 不会进入进程环境变量 → 内置工具必然报 "TAVILY_API_KEY is not set"。
                // 我们自己注册的 WebSearchTools / WebFetchTools 走 @Value，能读到 .env，
                // 因此关闭内置 web 工具，避免同名的 web_search 被内置实现覆盖。
                .disableWebTools()
                .compaction(CompactionConfig.builder()
                        .triggerMessages(properties.getCompactionTriggerMessages())
                        .keepMessages(properties.getCompactionKeepMessages())
                        .build());

        if (properties.isEnablePlanMode()) builder.enablePlanMode(true);
        if (properties.isEnableMetaTool()) builder.enableMetaTool(true);
        if (properties.isEnableTaskList()) builder.enableTaskList(true);

        return builder.build();
    }

    /**
     * 读「模型配置」页面的用户默认 CHAT 模型（ai_models 表）；
     * 查不到时回退 application.yml / .env 的默认值。
     */
    private Model buildModel(String userId) {
        String apiKey;
        String baseUrl;
        String modelName;

        if (userId != null && !userId.isBlank()) {
            try {
                java.util.UUID uid = java.util.UUID.fromString(userId);
                var cfg = modelRepository.findDefault(uid, "CHAT").orElse(null);
                if (cfg != null) {
                    apiKey = cfg.apiKey();
                    baseUrl = cfg.baseUrl();
                    modelName = cfg.modelName();
                    log.info("Agent model from DB (user={}): {} @ {}", userId, modelName, baseUrl);
                } else {
                    apiKey = defaultApiKey;
                    baseUrl = defaultBaseUrl;
                    modelName = defaultChatModel;
                    log.info("Agent model fallback to config default: {} @ {}", modelName, baseUrl);
                }
            } catch (Exception e) {
                apiKey = defaultApiKey;
                baseUrl = defaultBaseUrl;
                modelName = defaultChatModel;
                log.warn("Failed to resolve user model, fallback to default: {}", e.getMessage());
            }
        } else {
            apiKey = defaultApiKey;
            baseUrl = defaultBaseUrl;
            modelName = defaultChatModel;
        }

        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("未配置 CHAT 模型 API Key（到「模型配置」页面添加并设为默认）");
        }
        if (baseUrl == null || baseUrl.isBlank()) baseUrl = "https://api.openai.com";
        if (baseUrl.endsWith("/")) baseUrl = baseUrl.substring(0, baseUrl.length() - 1);

        return OpenAIChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelName)
                .baseUrl(baseUrl)
                .build();
    }

    /**
     * 清除某个 session 的缓存 agent（会话删除时调用）
     */
    public void evictAgent(String sessionId) {
        List<String> keys = new ArrayList<>(agentCache.keySet());
        for (String k : keys) {
            if (k.endsWith(":" + sessionId)) {
                closeQuietly(agentCache.remove(k));
            }
        }
    }

    /**
     * 清空全部缓存 agent：工具/MCP 注册表变化后必须调用，
     * 因为 Toolkit 是在 build 时快照进 agent 的，旧实例看不到新工具。
     */
    public void evictAll() {
        synchronized (agentCache) {
            agentCache.values().forEach(AgentScopeEngine::closeQuietly);
            agentCache.clear();
        }
        log.info("All cached agents evicted");
    }

    /**
     * 获取当前工具列表（用于前端展示）
     */
    public List<String> listToolNames() {
        return toolKitFactory.getToolNames();
    }

    /**
     * 工具列表（名称 + 描述）
     */
    public List<Map<String, Object>> listTools() {
        return toolKitFactory.getToolInfos();
    }

    @PreDestroy
    public void destroy() {
        evictAll();
        log.info("AgentScopeEngine destroyed");
    }

    public record AgentRunResult(String reply, String error, String sessionId) {}

    /**
     * 推给前端的一条流式事件。
     *
     * @param type    thinking / delta / tool_call / tool_args / tool_result / tool_end / notice
     * @param content 文本增量（thinking / delta / tool_args / tool_result / notice）
     * @param id      工具调用 id（tool_* 用）
     * @param name    工具名（tool_* 用）
     * @param state   工具结果状态（tool_end 用）
     */
    public record AgentStreamEvent(String type, String content, String id, String name, String state) {

        static AgentStreamEvent delta(String text) {
            return new AgentStreamEvent("delta", text, null, null, null);
        }

        static AgentStreamEvent thinking(String text) {
            return new AgentStreamEvent("thinking", text, null, null, null);
        }

        static AgentStreamEvent notice(String text) {
            return new AgentStreamEvent("notice", text, null, null, null);
        }

        static AgentStreamEvent tool(String type, String id, String name, String content) {
            return new AgentStreamEvent(type, content, id, name, null);
        }

        static AgentStreamEvent toolEnd(String id, String name, String state) {
            return new AgentStreamEvent("tool_end", null, id, name, state);
        }
    }
}
