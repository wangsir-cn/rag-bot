package com.example.ragbot.agent.engine;

import io.agentscope.core.tool.AgentTool;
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
import java.util.List;

/**
 * 收集 Spring 容器中所有带 @Tool 的 Bean，合并进 Toolkit
 * 在 ContextRefreshedEvent 时自动扫描注册
 */
@Component
public class ToolKitFactory implements ApplicationContextAware {

    private static final Logger log = LoggerFactory.getLogger(ToolKitFactory.class);

    private final com.example.ragbot.agent.config.AgentProperties properties;
    private final List<Object> toolBeans = new ArrayList<>();
    private final List<McpClientWrapper> mcpClients = new ArrayList<>();
    private ApplicationContext applicationContext;
    private boolean initialized = false;

    public ToolKitFactory(com.example.ragbot.agent.config.AgentProperties properties) {
        this.properties = properties;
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
                    toolBeans.add(bean);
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
        if (!toolBeans.contains(toolObj)) {
            toolBeans.add(toolObj);
        }
    }

    public Toolkit createToolkit() {
        Toolkit toolkit = new Toolkit();
        for (Object bean : toolBeans) {
            try {
                toolkit.registerTool(bean);
            } catch (Exception e) {
                log.warn("Failed to register tool bean {}: {}", bean.getClass().getSimpleName(), e.getMessage());
            }
        }
        // 注册 MCP 客户端
        for (McpClientWrapper mcp : mcpClients) {
            try {
                toolkit.registerMcpClient(mcp).block();
            } catch (Exception e) {
                log.warn("Failed to register MCP client: {}", e.getMessage());
            }
        }
        return toolkit;
    }

    public List<String> getToolNames() {
        List<String> names = new ArrayList<>();
        for (Object bean : toolBeans) {
            for (Method m : bean.getClass().getMethods()) {
                Tool tool = m.getAnnotation(Tool.class);
                if (tool != null) {
                    names.add(tool.name());
                }
            }
        }
        return names;
    }

    public void addMcpClient(McpClientWrapper client) {
        mcpClients.add(client);
    }

    public List<String> getMcpServerNames() {
        List<String> names = new ArrayList<>();
        for (McpClientWrapper c : mcpClients) {
            try {
                names.add(c.getName());
            } catch (Exception e) {
                names.add("unknown");
            }
        }
        return names;
    }
}
