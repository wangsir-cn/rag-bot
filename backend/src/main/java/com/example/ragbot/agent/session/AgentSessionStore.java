package com.example.ragbot.agent.session;

import com.example.ragbot.agent.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Agent 会话存档：同「对话记录」一样，按用户把每轮问答落到本地 JSON 文件。
 * <p>AgentScope 自己的 stateStore 只保存模型上下文，不便于前端还原工具调用过程，
 * 因此这里额外存一份「用户问题 + 助手回答 + 思考 + 工具步骤」，用于会话列表与历史回看。
 */
@Component
public class AgentSessionStore {

    private static final Logger log = LoggerFactory.getLogger(AgentSessionStore.class);
    private static final int MAX_STORED_RESULT = 4000;

    private final Path root;
    private final ObjectMapper mapper;
    private final Object lock = new Object();

    public AgentSessionStore(AgentProperties properties, ObjectMapper mapper) {
        this.root = Paths.get(properties.getSessionsPath()).toAbsolutePath().normalize();
        this.mapper = mapper;
        try {
            Files.createDirectories(root);
            log.info("Agent session store at {}", root);
        } catch (IOException e) {
            throw new IllegalStateException("无法创建 Agent 会话目录: " + root, e);
        }
    }

    public List<SessionMeta> list(String userId) {
        Path dir = userDir(userId);
        if (!Files.isDirectory(dir)) return List.of();
        List<SessionMeta> result = new ArrayList<>();
        try (var stream = Files.list(dir)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .forEach(p -> read(p).ifPresent(detail -> result.add(
                            new SessionMeta(detail.id(), detail.title(), detail.updatedAt(),
                                    detail.messages() == null ? 0 : detail.messages().size()))));
        } catch (IOException e) {
            log.warn("Failed to list agent sessions: {}", e.getMessage());
            return List.of();
        }
        result.sort(Comparator.comparingLong(SessionMeta::updatedAt).reversed());
        return result;
    }

    public Optional<SessionDetail> get(String userId, String sessionId) {
        return read(fileOf(userId, sessionId));
    }

    /**
     * 保存一轮问答；首次对话自动用问题生成会话标题。
     *
     * @return 会话标题
     */
    public String appendTurn(String userId, String sessionId, String question, Message answer) {
        synchronized (lock) {
            Path file = fileOf(userId, sessionId);
            SessionDetail existing = read(file).orElse(null);
            long now = System.currentTimeMillis();
            List<Message> messages = existing == null || existing.messages() == null
                    ? new ArrayList<>() : new ArrayList<>(existing.messages());

            String title = existing == null ? null : existing.title();
            if (title == null || title.isBlank()) title = titleOf(question);

            messages.add(new Message("USER", question, null, null, now, false));
            messages.add(answer);

            write(file, new SessionDetail(sessionId, title, now, messages));
            return title;
        }
    }

    public boolean rename(String userId, String sessionId, String title) {
        synchronized (lock) {
            Path file = fileOf(userId, sessionId);
            Optional<SessionDetail> existing = read(file);
            if (existing.isEmpty()) return false;
            SessionDetail d = existing.get();
            String clean = title == null ? "" : title.trim();
            if (clean.isBlank()) return false;
            write(file, new SessionDetail(d.id(), clip(clean, 60), System.currentTimeMillis(), d.messages()));
            return true;
        }
    }

    public boolean delete(String userId, String sessionId) {
        synchronized (lock) {
            try {
                return Files.deleteIfExists(fileOf(userId, sessionId));
            } catch (IOException e) {
                log.warn("Failed to delete agent session {}: {}", sessionId, e.getMessage());
                return false;
            }
        }
    }

    /**
     * 工具结果可能非常大（整篇网页、整段日志），只保留开头，避免会话文件膨胀。
     */
    public static String clipResult(String result) {
        if (result == null) return "";
        if (result.length() <= MAX_STORED_RESULT) return result;
        return result.substring(0, MAX_STORED_RESULT) + "\n…（结果过长已截断）";
    }

    private Optional<SessionDetail> read(Path file) {
        if (!Files.isRegularFile(file)) return Optional.empty();
        try {
            return Optional.ofNullable(mapper.readValue(file.toFile(), SessionDetail.class));
        } catch (Exception e) {
            log.warn("Failed to read agent session {}: {}", file.getFileName(), e.getMessage());
            return Optional.empty();
        }
    }

    private void write(Path file, SessionDetail detail) {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            mapper.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), detail);
            // 先写临时文件再原子替换，避免进程中断留下半个 JSON
            try {
                Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailed) {
                Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            log.error("Failed to write agent session {}", file, e);
        }
    }

    private Path userDir(String userId) {
        return root.resolve(safe(userId == null || userId.isBlank() ? "anonymous" : userId));
    }

    private Path fileOf(String userId, String sessionId) {
        return userDir(userId).resolve(safe(sessionId) + ".json");
    }

    /** 防路径穿越：只允许安全字符 */
    private String safe(String raw) {
        String s = raw.replaceAll("[^a-zA-Z0-9_-]", "_");
        return s.length() > 80 ? s.substring(0, 80) : s;
    }

    private String titleOf(String question) {
        String text = question == null ? "" : question
                .replaceAll("```[\\s\\S]*?```", " ")
                .replaceAll("[#>*`_\\[\\]]", "")
                .replaceAll("\\s+", " ")
                .trim();
        if (text.isBlank()) return "新对话";
        return clip(text, 24);
    }

    private String clip(String text, int max) {
        if (text.length() <= max) return text;
        return text.substring(0, max) + "…";
    }

    public record SessionMeta(String id, String title, long updatedAt, int messageCount) {}

    public record SessionDetail(String id, String title, long updatedAt, List<Message> messages) {}

    public record Message(String role, String content, String thinking,
                          List<ToolStep> tools, long at, boolean error) {}

    public record ToolStep(String id, String name, String args, String result,
                           String state, long elapsedMs) {}
}
