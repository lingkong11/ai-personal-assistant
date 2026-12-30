package com.ai.kb.agent.tool;

import com.ai.kb.agent.AgentTrace;
import com.ai.kb.entity.KnowledgeBase;
import com.ai.kb.service.EmbeddingService;
import com.ai.kb.service.KnowledgeBaseService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 知识库工具：让 Agent 在「当前用户可访问的知识库」范围内做 RAG 检索。
 *
 * 工具实例按请求创建并绑定 userId，天然做了租户隔离：
 * 检索范围永远限制在 findAccessible(userId) 返回的知识库内。
 */
@Slf4j
public class KnowledgeTools {

    private static final int MAX_KB_SCAN = 5;

    private final UUID userId;
    private final KnowledgeBaseService knowledgeBaseService;
    private final EmbeddingService embeddingService;
    private final AgentTrace trace;
    private final int topK;

    public KnowledgeTools(UUID userId,
                          KnowledgeBaseService knowledgeBaseService,
                          EmbeddingService embeddingService,
                          AgentTrace trace,
                          int topK) {
        this.userId = userId;
        this.knowledgeBaseService = knowledgeBaseService;
        this.embeddingService = embeddingService;
        this.trace = trace;
        this.topK = topK;
    }

    @Tool(name = "list_knowledge_bases", description = "列出当前用户可访问的知识库（名称、ID、描述）。当用户询问「我有哪些知识库」或需要确认可检索范围时调用。")
    public String listKnowledgeBases() {
        long start = System.currentTimeMillis();
        List<KnowledgeBase> kbs = knowledgeBaseService.findAccessible(userId);
        String output = kbs.isEmpty()
                ? "当前用户还没有可访问的知识库。"
                : kbs.stream()
                    .map(kb -> "- " + kb.getName() + "（id=" + kb.getId() + "）"
                            + (kb.getDescription() == null || kb.getDescription().isBlank() ? "" : "：" + kb.getDescription()))
                    .collect(Collectors.joining("\n"));
        trace.addStep("list_knowledge_bases", "userId=" + userId, output, System.currentTimeMillis() - start);
        return output;
    }

    @Tool(name = "search_knowledge_base", description = "在当前用户的个人知识库中做语义检索，返回最相关的文档片段。回答任何与用户文档/资料相关的问题前，必须先调用本工具。")
    public String searchKnowledgeBase(
            @ToolParam(description = "检索问题或关键词") String query,
            @ToolParam(description = "可选：知识库名称（模糊匹配）。留空则在所有可访问的知识库中检索", required = false) String knowledgeBaseName) {
        long start = System.currentTimeMillis();
        String input = "query=" + query + (knowledgeBaseName == null || knowledgeBaseName.isBlank() ? "" : ", kb=" + knowledgeBaseName);
        try {
            if (query == null || query.isBlank()) {
                return record("search_knowledge_base", input, "检索内容不能为空", start);
            }
            List<KnowledgeBase> kbs = knowledgeBaseService.findAccessible(userId);
            if (knowledgeBaseName != null && !knowledgeBaseName.isBlank()) {
                String name = knowledgeBaseName.trim().toLowerCase();
                kbs = kbs.stream().filter(kb -> kb.getName() != null && kb.getName().toLowerCase().contains(name)).toList();
            }
            if (kbs.isEmpty()) {
                return record("search_knowledge_base", input, "没有找到匹配的知识库（或用户无访问权限）。", start);
            }

            List<Hit> hits = new ArrayList<>();
            for (KnowledgeBase kb : kbs.stream().limit(MAX_KB_SCAN).toList()) {
                List<Map<String, Object>> results = embeddingService.search(kb.getId(), query, topK);
                for (Map<String, Object> r : results) {
                    Object content = r.get("content");
                    Object score = r.get("score");
                    if (content == null) {
                        continue;
                    }
                    hits.add(new Hit(kb.getName(), String.valueOf(content),
                            score instanceof Number n ? n.doubleValue() : 0d));
                }
            }
            if (hits.isEmpty()) {
                return record("search_knowledge_base", input, "知识库中没有检索到相关内容（可能尚未上传文档，或文档还没有被向量化）。", start);
            }
            hits.sort(Comparator.comparingDouble(Hit::score).reversed());
            List<Hit> top = hits.stream().limit(topK).toList();

            trace.addSources(top.stream().map(h -> new AgentTrace.SourceRef(h.kbName(), clip(h.content(), 400), h.score())).toList());

            StringBuilder sb = new StringBuilder();
            int i = 1;
            for (Hit h : top) {
                sb.append("[").append(i++).append("] 知识库《").append(h.kbName()).append("》 相似度 ")
                        .append(String.format("%.3f", h.score())).append("\n").append(clip(h.content(), 800)).append("\n\n");
            }
            return record("search_knowledge_base", input, sb.toString().trim(), start);
        } catch (Exception e) {
            log.warn("[Agent] 知识库检索失败: {}", e.getMessage());
            return record("search_knowledge_base", input, "检索出错: " + e.getMessage(), start);
        }
    }

    private String record(String tool, String input, String output, long start) {
        trace.addStep(tool, input, output, System.currentTimeMillis() - start);
        return output;
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    private record Hit(String kbName, String content, double score) {}
}
