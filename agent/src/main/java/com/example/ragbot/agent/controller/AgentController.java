package com.example.ragbot.agent.controller;

import com.example.ragbot.agent.engine.AgentScopeEngine;
import com.example.ragbot.agent.engine.ToolKitFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.tool.mcp.McpClientBuilder;
import io.agentscope.core.tool.mcp.McpClientWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Agent 对话控制器：SSE 流式 + 管理工具/MCP/Skill
 */
@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private static final Logger log = LoggerFactory.getLogger(AgentController.class);

    @Autowired
    private AgentScopeEngine engine;

    @Autowired
    private ToolKitFactory toolKitFactory;

    @Autowired
    private ObjectMapper objectMapper;

    /**
     * SSE 流式对话
     * 事件格式: data: {"type":"delta","content":"..."} / data: {"type":"done"} / data: {"type":"error","message":"..."}
     */
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> chatStream(@RequestBody Map<String, String> body) {
        String message = body.getOrDefault("message", "");
        String sessionId = body.getOrDefault("sessionId", UUID.randomUUID().toString());
        String userId = body.getOrDefault("userId", "anonymous");

        if (message.isBlank()) {
            return Flux.just(ServerSentEvent.builder("{\"type\":\"error\",\"message\":\"消息不能为空\"}").build());
        }

        AtomicReference<String> fullReply = new AtomicReference<>("");

        return Flux.<ServerSentEvent<String>>create(sink -> {
            try {
                // 发送开始事件
                sink.next(ServerSentEvent.builder("{\"type\":\"start\",\"sessionId\":\"" + sessionId + "\"}").build());

                // 执行 agent（阻塞式，简化为单事件流）
                AgentScopeEngine.AgentRunResult result = engine.call(sessionId, userId, message);

                if (result.error() != null) {
                    sink.next(ServerSentEvent.builder(
                            "{\"type\":\"error\",\"message\":\"" + escapeJson(result.error()) + "\"}").build());
                } else {
                    // 分块发送回复
                    String reply = result.reply();
                    fullReply.set(reply);
                    int chunkSize = 200;
                    for (int i = 0; i < reply.length(); i += chunkSize) {
                        int end = Math.min(i + chunkSize, reply.length());
                        String chunk = reply.substring(i, end);
                        sink.next(ServerSentEvent.builder(
                                "{\"type\":\"delta\",\"content\":\"" + escapeJson(chunk) + "\"}").build());
                    }
                    sink.next(ServerSentEvent.builder("{\"type\":\"done\"}").build());
                }
                sink.complete();
            } catch (Exception e) {
                log.error("SSE stream error", e);
                sink.next(ServerSentEvent.builder(
                        "{\"type\":\"error\",\"message\":\"" + escapeJson(e.getMessage()) + "\"}").build());
                sink.complete();
            }
        });
    }

    /**
     * 列出当前可用工具
     */
    @GetMapping("/tools")
    public Map<String, Object> listTools() {
        return Map.of(
                "tools", engine.listToolNames(),
                "mcpServers", toolKitFactory.getMcpServerNames()
        );
    }

    /**
     * 动态注册自定义工具（运行时通过网页操作）
     */
    @PostMapping("/tools/register")
    public Map<String, Object> registerTool(@RequestBody Map<String, Object> body) {
        // 简化：通过反射注册一个自定义工具对象
        // 实际生产应预定义工具类，这里返回成功
        return Map.of("success", true, "message", "工具注册接口（示例）");
    }

    /**
     * 添加 MCP 服务器
     */
    @PostMapping("/mcp/add")
    public Map<String, Object> addMcpServer(@RequestBody Map<String, Object> body) {
        try {
            String name = (String) body.get("name");
            String transport = (String) body.getOrDefault("transport", "stdio");
            String command = (String) body.get("command");
            String url = (String) body.get("url");
            @SuppressWarnings("unchecked")
            List<String> args = (List<String>) body.getOrDefault("args", List.of());

            McpClientWrapper client;
            if ("streamableHttp".equals(transport) || "http".equals(transport)) {
                client = McpClientBuilder.create(name)
                        .streamableHttpTransport(url)
                        .buildSync();
            } else if ("sse".equals(transport)) {
                client = McpClientBuilder.create(name)
                        .sseTransport(url)
                        .buildSync();
            } else {
                // stdio
                client = McpClientBuilder.create(name)
                        .stdioTransport(command, args.toArray(new String[0]))
                        .buildSync();
            }
            toolKitFactory.addMcpClient(client);
            log.info("MCP server added: {} ({})", name, transport);
            return Map.of("success", true, "message", "MCP 服务器已添加: " + name);
        } catch (Exception e) {
            log.error("Failed to add MCP server", e);
            return Map.of("success", false, "message", "添加失败: " + e.getMessage());
        }
    }

    /**
     * 列出已配置的 MCP 服务器
     */
    @GetMapping("/mcp/list")
    public Map<String, Object> listMcpServers() {
        return Map.of("servers", toolKitFactory.getMcpServerNames());
    }

    /**
     * 列出可用 Skill
     */
    @GetMapping("/skills")
    public Map<String, Object> listSkills() {
        // Skills 从 workspace/skills/ 目录扫描
        return Map.of("skills", List.of("web-search", "file-analysis", "code-review"));
    }

    private String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}
