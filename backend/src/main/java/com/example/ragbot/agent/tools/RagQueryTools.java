package com.example.ragbot.agent.tools;

import com.example.ragbot.domain.ChunkRecordV2;
import com.example.ragbot.domain.DocumentRecord;
import com.example.ragbot.domain.RetrievedChunk;
import com.example.ragbot.dto.KbDtos;
import com.example.ragbot.repository.DocumentRepositoryV2;
import com.example.ragbot.service.KnowledgeBaseService;
import com.example.ragbot.service.RetrievalServiceV2;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 知识库检索工具（RAG）。
 *
 * <p>关键点：<b>不走 HTTP 自调用</b>。早先版本用 HttpClient 请求
 * {@code /api/kb} 与 {@code /api/kb/{id}/search}，但这两个接口都在
 * {@code anyRequest().authenticated()} 后面，内部请求没有 JWT，必然 401；
 * 而且 {@code /api/kb/{id}/search} 端点根本不存在（404）。
 *
 * <p>因此改为直接调用 {@link KnowledgeBaseService} / {@link RetrievalServiceV2}，
 * 用构造时传入的 {@code userId} 做权限边界——「能列出/能检索」的集合恒等于该用户在
 * 「知识库管理」里能看到的集合。因为工具带用户态，本类由
 * {@code ToolKitFactory} 按 agent（userId）实例化，而不是 Spring 单例 Bean。
 */
public class RagQueryTools {

    private static final Logger log = LoggerFactory.getLogger(RagQueryTools.class);
    private static final int MAX_TOTAL_CHARS = 6000;
    private static final int MAX_CHUNK_CHARS = 1200;

    private final UUID userId;
    private final KnowledgeBaseService kbService;
    private final RetrievalServiceV2 retrievalService;
    private final DocumentRepositoryV2 documentRepo;

    public RagQueryTools(UUID userId, KnowledgeBaseService kbService,
                         RetrievalServiceV2 retrievalService, DocumentRepositoryV2 documentRepo) {
        this.userId = userId;
        this.kbService = kbService;
        this.retrievalService = retrievalService;
        this.documentRepo = documentRepo;
    }

    @Tool(name = "rag_query",
            description = "在当前用户的知识库中检索相关文档片段。knowledgeBaseId 可传知识库 UUID 或名称；不传时若只有一个知识库则自动使用。"
                    + "不确定知识库 ID 时先调用 list_knowledge_bases。")
    public String ragQuery(
            @ToolParam(name = "query", description = "检索问题", required = true) String query,
            @ToolParam(name = "knowledgeBaseId", description = "知识库 UUID 或名称；只有一个知识库时可省略") String knowledgeBaseId,
            @ToolParam(name = "topK", description = "返回结果数，默认 5") Integer topK) {
        if (query == null || query.isBlank()) return "检索失败：query 不能为空";
        if (userId == null) return "检索失败：当前会话未绑定登录用户，无法访问知识库";

        int k = topK != null && topK > 0 ? Math.min(topK, 20) : 5;
        List<KbDtos.KbVO> kbs = kbService.list(userId);
        if (kbs.isEmpty()) {
            return "当前用户还没有任何知识库。请先到「知识库管理」创建知识库并上传文档。";
        }
        if (knowledgeBaseId == null || knowledgeBaseId.isBlank()) {
            if (kbs.size() > 1) {
                return "你有多个知识库，请指定要检索哪一个（UUID 或名称）：\n" + formatKbList(kbs);
            }
            knowledgeBaseId = kbs.get(0).id().toString();
        }

        KbDtos.KbVO kb = resolveKb(kbs, knowledgeBaseId);
        if (kb == null) {
            return "未找到知识库「" + knowledgeBaseId + "」。当前可用的知识库：\n" + formatKbList(kbs);
        }
        if (kb.chunkCount() <= 0) {
            return "知识库「" + kb.name() + "」暂时没有可检索的切片（文档可能还在解析/向量化，或上传失败）。";
        }

        log.info("RAG query: user={}, kb={}({}), query={}", userId, kb.name(), kb.id(), query);
        try {
            var outcome = retrievalService.retrieve(query, kb.id());
            List<RetrievedChunk> chunks = outcome.chunks();
            if (chunks == null || chunks.isEmpty()) {
                return "在知识库「" + kb.name() + "」中没有检索到与「" + query + "」相关的内容。"
                        + "可以换个说法，或确认该库文档是否已成功向量化。";
            }
            int limit = Math.min(k, chunks.size());
            StringBuilder sb = new StringBuilder();
            sb.append("在知识库「").append(kb.name()).append("」中检索到 ")
                    .append(limit).append(" 条相关片段：\n");
            Map<UUID, String> docNames = new HashMap<>();
            for (int i = 0; i < limit; i++) {
                RetrievedChunk hit = chunks.get(i);
                ChunkRecordV2 c = hit.chunk();
                if (c == null) continue;
                String docName = docNames.computeIfAbsent(c.documentId(), id ->
                        documentRepo.findById(id).map(DocumentRecord::filename).orElse("未知文档"));
                sb.append("\n[").append(i + 1).append("] 《").append(docName)
                        .append("》 切片 #").append(c.chunkIndex())
                        .append("（").append(c.chunkType())
                        .append("，相关度 ").append(String.format("%.3f", hit.score())).append("）\n");
                if ("QA".equalsIgnoreCase(c.chunkType()) && c.answer() != null) {
                    sb.append("问：").append(cut(c.content())).append("\n答：").append(cut(c.answer())).append("\n");
                } else {
                    sb.append(cut(c.content())).append("\n");
                }
                if (sb.length() > MAX_TOTAL_CHARS) {
                    sb.append("\n...(结果过长已截断)");
                    break;
                }
            }
            return sb.toString();
        } catch (Exception e) {
            log.error("RAG query failed: kb={}, query={}", kb.id(), query, e);
            return "知识库检索失败：" + rootMessage(e);
        }
    }

    @Tool(name = "list_knowledge_bases",
            description = "列出当前用户可访问的知识库（含 UUID、名称、文档数与切片数）。检索前先用它确认 knowledgeBaseId。")
    public String listKnowledgeBases() {
        if (userId == null) return "当前会话未绑定登录用户，无法访问知识库";
        try {
            List<KbDtos.KbVO> kbs = kbService.list(userId);
            if (kbs.isEmpty()) return "当前用户还没有任何知识库。";
            return "当前用户可访问的知识库（共 " + kbs.size() + " 个）：\n" + formatKbList(kbs);
        } catch (Exception e) {
            log.error("list knowledge bases failed, user={}", userId, e);
            return "获取知识库列表失败：" + rootMessage(e);
        }
    }

    /** 按 UUID 或名称（精确 → 忽略大小写 → 包含）匹配用户自己的知识库 */
    private KbDtos.KbVO resolveKb(List<KbDtos.KbVO> kbs, String key) {
        if (key == null || key.isBlank()) return kbs.size() == 1 ? kbs.get(0) : null;
        String raw = key.trim();
        try {
            UUID id = UUID.fromString(raw);
            Optional<KbDtos.KbVO> byId = kbs.stream().filter(k -> k.id().equals(id)).findFirst();
            if (byId.isPresent()) return byId.get();
        } catch (IllegalArgumentException ignored) {
            // 不是 UUID，按名称匹配
        }
        Optional<KbDtos.KbVO> exact = kbs.stream().filter(k -> raw.equals(k.name())).findFirst();
        if (exact.isPresent()) return exact.get();
        Optional<KbDtos.KbVO> ignoreCase = kbs.stream()
                .filter(k -> k.name() != null && k.name().equalsIgnoreCase(raw)).findFirst();
        if (ignoreCase.isPresent()) return ignoreCase.get();
        List<KbDtos.KbVO> fuzzy = new ArrayList<>();
        for (KbDtos.KbVO k : kbs) {
            if (k.name() != null && (k.name().contains(raw) || raw.contains(k.name()))) fuzzy.add(k);
        }
        return fuzzy.size() == 1 ? fuzzy.get(0) : null;
    }

    private String formatKbList(List<KbDtos.KbVO> kbs) {
        StringBuilder sb = new StringBuilder();
        for (KbDtos.KbVO k : kbs) {
            sb.append("- ").append(k.name()).append("  id=").append(k.id())
                    .append("  文档 ").append(k.documentCount())
                    .append(" / 切片 ").append(k.chunkCount());
            if (k.description() != null && !k.description().isBlank()) {
                sb.append("  (").append(k.description()).append(")");
            }
            sb.append("\n");
        }
        return sb.toString();
    }

    private String cut(String text) {
        if (text == null) return "";
        return text.length() > MAX_CHUNK_CHARS ? text.substring(0, MAX_CHUNK_CHARS) + "..." : text;
    }

    private String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        String msg = t.getMessage();
        return msg == null || msg.isBlank() ? t.getClass().getSimpleName() : msg;
    }
}
