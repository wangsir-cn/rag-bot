package com.example.ragbot.agent.controller;

import com.example.ragbot.agent.engine.AgentScopeEngine;
import com.example.ragbot.agent.engine.ToolKitFactory;
import com.example.ragbot.agent.session.AgentSessionStore;
import com.example.ragbot.agent.skill.AgentSkillService;
import com.example.ragbot.agent.tools.WebSearchTools;
import com.example.ragbot.security.CurrentUser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.tool.mcp.McpClientBuilder;
import io.agentscope.core.tool.mcp.McpClientWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Agent 对话控制器：SSE 流式 + 会话历史 + 工具/MCP/技能管理
 * <p>SSE 事件（event 名 + JSON data）：
 * <ul>
 *   <li>start {sessionId}</li>
 *   <li>thinking {content} / delta {content}</li>
 *   <li>tool_call {id,name} / tool_args {id,content} / tool_result {id,content} / tool_end {id,state}</li>
 *   <li>notice {content} / done {sessionId,title,elapsedMs} / error {message}</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private static final Logger log = LoggerFactory.getLogger(AgentController.class);
    private static final int MAX_MESSAGE_LENGTH = 20000;

    private final AgentScopeEngine engine;
    private final ToolKitFactory toolKitFactory;
    private final AgentSessionStore sessionStore;
    private final AgentSkillService skillService;
    private final WebSearchTools webSearchTools;
    private final ObjectMapper objectMapper;
    private final CurrentUser currentUser;

    public AgentController(AgentScopeEngine engine, ToolKitFactory toolKitFactory,
                           AgentSessionStore sessionStore, AgentSkillService skillService,
                           WebSearchTools webSearchTools,
                           ObjectMapper objectMapper, CurrentUser currentUser) {
        this.engine = engine;
        this.toolKitFactory = toolKitFactory;
        this.sessionStore = sessionStore;
        this.skillService = skillService;
        this.webSearchTools = webSearchTools;
        this.objectMapper = objectMapper;
        this.currentUser = currentUser;
    }

    // ==================== 对话 ====================

    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> chatStream(@RequestBody Map<String, String> body) {
        String message = body.getOrDefault("message", "").trim();
        String sessionId = body.getOrDefault("sessionId", "").trim();
        if (sessionId.isBlank()) sessionId = UUID.randomUUID().toString();

        if (message.isBlank()) {
            return Flux.just(event("error", Map.of("message", "消息不能为空")));
        }
        if (message.length() > MAX_MESSAGE_LENGTH) {
            message = message.substring(0, MAX_MESSAGE_LENGTH);
        }

        String userId;
        try {
            userId = currentUser.id().toString();
        } catch (Exception e) {
            return Flux.just(event("error", Map.of("message", "请先登录")));
        }

        final String sid = sessionId;
        final String uid = userId;
        final long startedAt = System.currentTimeMillis();
        RunContext run = new RunContext(uid, sid, message);

        Flux<ServerSentEvent<String>> deltas = engine.streamCall(sid, uid, message)
                .map(ev -> {
                    run.accept(ev);
                    return event(ev.type(), eventPayload(ev));
                });

        return Flux.concat(
                        Flux.just(event("start", Map.of("sessionId", sid))),
                        deltas,
                        Flux.defer(() -> {
                            String title = run.persist(false, null);
                            Map<String, Object> done = new LinkedHashMap<>();
                            done.put("sessionId", sid);
                            done.put("title", title);
                            done.put("elapsedMs", System.currentTimeMillis() - startedAt);
                            return Flux.just(event("done", done));
                        }))
                .onErrorResume(e -> {
                    String reason = e.getMessage() == null || e.getMessage().isBlank()
                            ? "Agent 执行失败" : e.getMessage();
                    log.error("Agent stream failed, session={}", sid, e);
                    run.persist(true, reason);
                    return Flux.just(event("error", Map.of("message", reason)));
                })
                .doOnCancel(() -> {
                    // 用户主动停止：把已生成的部分保留下来，刷新后仍能看到
                    run.persist(true, "已手动停止");
                    log.info("Agent stream cancelled by client, session={}", sid);
                });
    }

    private Map<String, Object> eventPayload(AgentScopeEngine.AgentStreamEvent ev) {
        Map<String, Object> payload = new LinkedHashMap<>();
        switch (ev.type()) {
            case "tool_call" -> {
                payload.put("id", ev.id());
                payload.put("name", ev.name());
            }
            case "tool_args", "tool_result" ->
                    payload.put("id", ev.id());
            case "tool_end" -> {
                payload.put("id", ev.id());
                payload.put("state", ev.state());
            }
            default -> {
                // thinking / delta / notice 只传文本
            }
        }
        if (ev.content() != null) payload.put("content", ev.content());
        if (ev.name() != null && !"tool_call".equals(ev.type())) payload.put("name", ev.name());
        return payload;
    }

    // ==================== 会话 ====================

    @GetMapping("/sessions")
    public Map<String, Object> listSessions() {
        try {
            return Map.of("sessions", sessionStore.list(currentUser.id().toString()));
        } catch (Exception e) {
            return Map.of("sessions", List.of());
        }
    }

    @GetMapping("/sessions/{sessionId}")
    public ResponseEntity<Map<String, Object>> getSession(@PathVariable String sessionId) {
        try {
            return sessionStore.get(currentUser.id().toString(), sessionId)
                    .<ResponseEntity<Map<String, Object>>>map(detail -> ResponseEntity.ok(Map.of(
                            "session", detail)))
                    .orElseGet(() -> ResponseEntity.status(404)
                            .body(Map.of("error", "会话不存在")));
        } catch (Exception e) {
            return ResponseEntity.status(401).body(Map.of("error", "未登录"));
        }
    }

    @PatchMapping("/sessions/{sessionId}")
    public Map<String, Object> renameSession(@PathVariable String sessionId,
                                             @RequestBody Map<String, String> body) {
        String title = str(body.get("title"));
        boolean ok = sessionStore.rename(currentUser.id().toString(), sessionId, title);
        return ok ? Map.of("success", true, "title", title)
                : Map.of("success", false, "message", "会话不存在或标题为空");
    }

    @DeleteMapping("/sessions/{sessionId}")
    public Map<String, Object> deleteSession(@PathVariable String sessionId) {
        // 先清掉内存里的 agent，避免它继续占用会话记忆/沙箱
        engine.evictAgent(sessionId);
        boolean ok = sessionStore.delete(currentUser.id().toString(), sessionId);
        return Map.of("success", ok);
    }

    // ==================== 工具 / MCP / 技能 ====================

    @GetMapping("/tools")
    public Map<String, Object> listTools() {
        return Map.of(
                "tools", engine.listTools(),
                "mcpServers", toolKitFactory.getMcpServerNames(),
                "webSearch", Map.of(
                        "provider", webSearchTools.currentProvider(),
                        "tavilyConfigured", webSearchTools.isTavilyConfigured(),
                        "tavilySuspended", webSearchTools.isTavilySuspended()));
    }

    @GetMapping("/skills")
    public Map<String, Object> listSkills() {
        return Map.of("skills", skillService.list());
    }

    @PostMapping("/mcp/add")
    public Map<String, Object> addMcpServer(@RequestBody Map<String, Object> body) {
        String name = str(body.get("name"));
        String transport = str(body.getOrDefault("transport", "stdio"));
        if (name.isBlank()) {
            return Map.of("success", false, "message", "请填写名称");
        }

        McpClientWrapper client = null;
        try {
            if ("streamableHttp".equals(transport) || "http".equals(transport)) {
                String url = str(body.get("url"));
                if (url.isBlank()) return Map.of("success", false, "message", "请填写 URL");
                client = McpClientBuilder.create(name).streamableHttpTransport(url).buildSync();
            } else if ("sse".equals(transport)) {
                String url = str(body.get("url"));
                if (url.isBlank()) return Map.of("success", false, "message", "请填写 URL");
                client = McpClientBuilder.create(name).sseTransport(url).buildSync();
            } else {
                String command = str(body.get("command"));
                if (command.isBlank()) return Map.of("success", false, "message", "请填写启动命令");
                List<String> args = new ArrayList<>();
                Object rawArgs = body.get("args");
                if (rawArgs instanceof List<?> list) {
                    for (Object a : list) {
                        if (a != null && !String.valueOf(a).isBlank()) args.add(String.valueOf(a));
                    }
                }
                client = McpClientBuilder.create(name)
                        .stdioTransport(command, args.toArray(new String[0]))
                        .buildSync();
            }

            toolKitFactory.addMcpClient(client);
            // Toolkit 在 agent 构建时快照，必须丢掉旧实例，新工具才会生效
            engine.evictAll();
            log.info("MCP server added: {} ({})", name, transport);
            return Map.of("success", true, "message", "MCP 服务器已添加：" + name);
        } catch (Exception e) {
            if (client != null) {
                try {
                    client.close();
                } catch (Exception ignored) {
                    // ignore
                }
            }
            log.error("Failed to add MCP server {}", name, e);
            return Map.of("success", false, "message", "添加失败：" + e.getMessage());
        }
    }

    @DeleteMapping("/mcp/{name}")
    public Map<String, Object> removeMcpServer(@PathVariable String name) {
        boolean removed = toolKitFactory.removeMcpClient(name);
        if (removed) engine.evictAll();
        return Map.of("success", removed, "message", removed ? "已移除：" + name : "未找到该 MCP 服务器");
    }

    // ==================== 内部 ====================

    private String str(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private ServerSentEvent<String> event(String name, Object payload) {
        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            json = "{}";
        }
        return ServerSentEvent.<String>builder(json).event(name).build();
    }

    /**
     * 单轮流式执行期间的状态：累计正文/思考/工具步骤，结束时落盘。
     */
    private final class RunContext {
        private final String userId;
        private final String sessionId;
        private final String question;
        private final StringBuilder answer = new StringBuilder();
        private final StringBuilder thinking = new StringBuilder();
        private final Map<String, ToolAcc> tools = new LinkedHashMap<>();
        private final AtomicBoolean saved = new AtomicBoolean(false);

        private RunContext(String userId, String sessionId, String question) {
            this.userId = userId;
            this.sessionId = sessionId;
            this.question = question;
        }

        void accept(AgentScopeEngine.AgentStreamEvent ev) {
            switch (ev.type()) {
                case "delta" -> answer.append(ev.content());
                case "thinking" -> thinking.append(ev.content());
                case "tool_call" -> tools.put(ev.id(), new ToolAcc(ev.id(), ev.name()));
                case "tool_args" -> {
                    ToolAcc acc = tools.get(ev.id());
                    if (acc == null) {
                        acc = new ToolAcc(ev.id(), ev.name());
                        tools.put(ev.id(), acc);
                    }
                    acc.args.append(ev.content());
                }
                case "tool_result" -> {
                    ToolAcc acc = tools.get(ev.id());
                    if (acc != null && acc.result.length() < 20000) acc.result.append(ev.content());
                }
                case "tool_end" -> {
                    ToolAcc acc = tools.get(ev.id());
                    if (acc != null) {
                        acc.state = ev.state() == null ? "SUCCESS" : ev.state();
                        acc.elapsedMs = System.currentTimeMillis() - acc.startedAt;
                    }
                }
                default -> {
                    // notice 只推给前端，不入库
                }
            }
        }

        String persist(boolean error, String errorText) {
            if (!saved.compareAndSet(false, true)) return null;
            if (answer.isEmpty() && tools.isEmpty() && !error) return null;

            String content = answer.toString();
            if (content.isBlank() && error) {
                content = errorText == null ? "（本轮没有生成内容）" : "本轮执行中断：" + errorText;
            }

            List<AgentSessionStore.ToolStep> steps = new ArrayList<>();
            for (ToolAcc acc : tools.values()) {
                steps.add(new AgentSessionStore.ToolStep(
                        acc.id,
                        acc.name,
                        acc.args.toString(),
                        AgentSessionStore.clipResult(acc.result.toString()),
                        acc.state,
                        acc.elapsedMs));
            }

            AgentSessionStore.Message assistant = new AgentSessionStore.Message(
                    "ASSISTANT",
                    content,
                    thinking.isEmpty() ? null : thinking.toString(),
                    steps,
                    System.currentTimeMillis(),
                    error && answer.isEmpty());

            try {
                return sessionStore.appendTurn(userId, sessionId, question, assistant);
            } catch (Exception e) {
                log.error("Failed to persist agent session {}", sessionId, e);
                return null;
            }
        }
    }

    private static final class ToolAcc {
        private final String id;
        private final String name;
        private final StringBuilder args = new StringBuilder();
        private final StringBuilder result = new StringBuilder();
        private final long startedAt = System.currentTimeMillis();
        private String state = "RUNNING";
        private long elapsedMs = 0;

        private ToolAcc(String id, String name) {
            this.id = id;
            this.name = name == null ? "tool" : name;
        }
    }
}
