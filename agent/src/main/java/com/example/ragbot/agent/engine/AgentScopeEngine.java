package com.example.ragbot.agent.engine;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.UserMessage;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import io.agentscope.core.state.JsonFileAgentStateStore;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AgentScope Harness Agent 引擎
 * - HarnessAgent（企业级：Workspace + 记忆 + 会话持久化 + 子智能体 + 压缩 + Plan Mode）
 * - 动态注册工具
 * - 按 sessionId/userId 隔离状态
 */
@Component
public class AgentScopeEngine {

    private static final Logger log = LoggerFactory.getLogger(AgentScopeEngine.class);

    @Autowired
    private com.example.ragbot.agent.config.AgentProperties properties;

    @Autowired
    private ToolKitFactory toolKitFactory;

    // 每个 sessionId 对应一个 agent 实例（按需创建，LRU 淘汰）
    private final Map<String, HarnessAgent> agentCache = new ConcurrentHashMap<>();
    private static final int MAX_CACHED_AGENTS = 50;

    /**
     * 执行一轮对话（阻塞式，返回最终消息）
     */
    public AgentRunResult call(String sessionId, String userId, String message) {
        HarnessAgent agent = getOrCreateAgent(sessionId);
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
     * 获取或创建 HarnessAgent（按 sessionId 缓存）
     */
    private HarnessAgent getOrCreateAgent(String sessionId) {
        return agentCache.computeIfAbsent(sessionId, sid -> {
            try {
                return buildAgent();
            } catch (Exception e) {
                log.error("Failed to build agent for session {}", sid, e);
                throw new RuntimeException("Agent 初始化失败: " + e.getMessage(), e);
            }
        });
    }

    private HarnessAgent buildAgent() {
        HarnessAgent.Builder builder = HarnessAgent.builder()
                .name("rag-bot-agent")
                .sysPrompt(properties.getSysPrompt())
                .model(properties.getModel())
                .toolkit(toolKitFactory.createToolkit())
                .workspace(Paths.get(properties.getWorkspacePath()))
                .stateStore(new JsonFileAgentStateStore(
                        Paths.get(properties.getStateStorePath())))
                .compaction(CompactionConfig.builder()
                        .triggerMessages(properties.getCompactionTriggerMessages())
                        .keepMessages(properties.getCompactionKeepMessages())
                        .build());

        if (properties.isEnableMetaTool()) builder.enableMetaTool(true);
        if (properties.isEnableTaskList()) builder.enableTaskList(true);

        return builder.build();
    }

    /**
     * 清除某个 session 的缓存 agent（会话切换时调用）
     */
    public void evictAgent(String sessionId) {
        agentCache.remove(sessionId);
    }

    /**
     * 获取当前工具列表（用于前端展示）
     */
    public List<String> listToolNames() {
        return toolKitFactory.getToolNames();
    }

    @PreDestroy
    public void destroy() {
        agentCache.clear();
        log.info("AgentScopeEngine destroyed");
    }

    public record AgentRunResult(String reply, String error, String sessionId) {}
}
