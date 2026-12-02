package com.example.ragbot.agent.engine;

import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.mcp.McpClientWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 收集 Spring 容器中所有带 @Tool 的 Bean，合并进 Toolkit
 * 在 ContextRefreshedEvent 时自动扫描注册
 */
@Component
public class ToolKitFactory implements ApplicationContextAware {

    private static final Logger log = LoggerFactory.getLogger(ToolKitFactory.class);

    private final com.example.ragbot.agent.config.AgentProperties properties;
    private final com.example.ragbot.service.KnowledgeBaseService knowledgeBaseService;
    private final com.example.ragbot.service.RetrievalServiceV2 retrievalService;
    private final com.example.ragbot.repository.DocumentRepositoryV2 documentRepository;
    private final List<Object> toolBeans = new ArrayList<>();
    private final List<McpClientWrapper> mcpClients = new ArrayList<>();
    private ApplicationContext applicationContext;
    private boolean initialized = false;

    public ToolKitFactory(com.example.ragbot.agent.config.AgentProperties properties,
                          com.example.ragbot.service.KnowledgeBaseService knowledgeBaseService,
                          com.example.ragbot.service.RetrievalServiceV2 retrievalService,
                          com.example.ragbot.repository.DocumentRepositoryV2 documentRepository) {
        this.properties = properties;
        this.knowledgeBaseService = knowledgeBaseService;
        this.retrievalService = retrievalService;
        this.documentRepository = documentRepository;
    }

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext;
    }

    /**
     * Spring 上下文刷新完成后，扫描所有 @Tool Bean 并注册
     */
    @EventListener(ContextRefreshedEvent.class)
    public void onContextRefreshed() {
        if (initialized) return;
        initialized = true;
        log.info("ToolKitFactory scanning for @Tool beans...");
        var beans = applicationContext.getBeanProvider(Object.class);
        beans.orderedStream().forEach(bean -> {
            for (Method m : bean.getClass().getMethods()) {
                if (m.isAnnotationPresent(Tool.class)) {
                    log.info("Registering tool bean: {} -> {}", bean.getClass().getSimpleName(), m.getAnnotation(Tool.class).name());
                    synchronized (toolBeans) {
                        if (!toolBeans.contains(bean)) toolBeans.add(bean);
                    }
                    break;
                }
            }
        });
        log.info("ToolKitFactory initialized. {} tool beans registered.", toolBeans.size());
    }

    /**
     * 动态添加自定义工具对象（运行时通过 API 添加）
     */
    public void registerTool(Object toolObj) {
        log.info("Dynamically registering tool: {}", toolObj.getClass().getSimpleName());
        synchronized (toolBeans) {
            if (!toolBeans.contains(toolObj)) {
                toolBeans.add(toolObj);
            }
        }
    }

    /** 构建 agent 的工具箱；userId 决定 RAG 工具能看到哪些知识库 */
    public Toolkit createToolkit(String userId) {
        Toolkit toolkit = new Toolkit();
        List<Object> beansSnapshot;
        synchronized (toolBeans) {
            beansSnapshot = new ArrayList<>(toolBeans);
        }
        for (Object bean : beansSnapshot) {
            try {
                toolkit.registerTool(bean);
            } catch (Exception e) {
                log.warn("Failed to register tool bean {}: {}", bean.getClass().getSimpleName(), e.getMessage());
            }
        }
        // RAG 工具带用户态（只能看/只能检索该用户的知识库），
        // 因此按 agent 实例化，不能注册成 Spring 单例 Bean
        try {
            toolkit.registerTool(new com.example.ragbot.agent.tools.RagQueryTools(
                    parseUserId(userId), knowledgeBaseService, retrievalService, documentRepository));
        } catch (Exception e) {
            log.warn("Failed to register RagQueryTools: {}", e.getMessage());
        }
        // 注册 MCP 客户端
        List<McpClientWrapper> clientsSnapshot;
        synchronized (mcpClients) {
            clientsSnapshot = new ArrayList<>(mcpClients);
        }
        for (McpClientWrapper mcp : clientsSnapshot) {
            try {
                toolkit.registerMcpClient(mcp).block();
            } catch (Exception e) {
                log.warn("Failed to register MCP client: {}", e.getMessage());
            }
        }
        return toolkit;
    }

    private java.util.UUID parseUserId(String userId) {
        if (userId == null || userId.isBlank() || "anonymous".equals(userId)) return null;
        try {
            return java.util.UUID.fromString(userId);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public List<String> getToolNames() {
        List<String> names = new ArrayList<>();
        for (Map<String, Object> info : getToolInfos()) {
            names.add(String.valueOf(info.get("name")));
        }
        return names;
    }

    /**
     * 工具列表（名称 + 描述，供前端展示）
     */
    public List<Map<String, Object>> getToolInfos() {
        List<Map<String, Object>> list = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        List<Object> beansSnapshot;
        synchronized (toolBeans) {
            beansSnapshot = new ArrayList<>(toolBeans);
        }
        for (Object bean : beansSnapshot) {
            appendToolInfo(list, seen, bean.getClass(), bean.getClass().getSimpleName());
        }
        // RAG 工具按用户实例化、不是 Spring Bean，这里单独补上描述
        appendToolInfo(list, seen, com.example.ragbot.agent.tools.RagQueryTools.class, "RagQueryTools");
        return list;
    }

    private void appendToolInfo(List<Map<String, Object>> list, Set<String> seen,
                                Class<?> clazz, String source) {
        for (Method m : clazz.getMethods()) {
            Tool tool = m.getAnnotation(Tool.class);
            if (tool == null || !seen.add(tool.name())) continue;
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("name", tool.name());
            info.put("description", tool.description());
            info.put("source", source);
            list.add(info);
        }
    }

    public void addMcpClient(McpClientWrapper client) {
        synchronized (mcpClients) {
            boolean duplicated = mcpClients.stream().anyMatch(c -> client.getName() != null
                    && client.getName().equals(c.getName()));
            if (duplicated) {
                try {
                    client.close();
                } catch (Exception ignored) {
                    // ignore
                }
                throw new IllegalStateException("同名 MCP 服务器已存在: " + client.getName());
            }
            mcpClients.add(client);
        }
    }

    /**
     * 移除 MCP 服务器（按名称）
     */
    public boolean removeMcpClient(String name) {
        synchronized (mcpClients) {
            for (int i = 0; i < mcpClients.size(); i++) {
                McpClientWrapper c = mcpClients.get(i);
                if (name != null && name.equals(c.getName())) {
                    mcpClients.remove(i);
                    try {
                        c.close();
                    } catch (Exception ignored) {
                        // ignore
                    }
                    return true;
                }
            }
        }
        return false;
    }

    public List<String> getMcpServerNames() {
        List<String> names = new ArrayList<>();
        List<McpClientWrapper> snapshot;
        synchronized (mcpClients) {
            snapshot = new ArrayList<>(mcpClients);
        }
        for (McpClientWrapper c : snapshot) {
            try {
                names.add(c.getName());
            } catch (Exception e) {
                names.add("unknown");
            }
        }
        return names;
    }
}
