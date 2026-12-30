package com.ai.kb.agent;

import com.ai.kb.agent.tool.KnowledgeTools;
import com.ai.kb.agent.tool.NoteTools;
import com.ai.kb.agent.tool.UtilityTools;
import com.ai.kb.service.AgentNoteService;
import com.ai.kb.service.EmbeddingService;
import com.ai.kb.service.KnowledgeBaseService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 本地规则引擎（Mock 模式）。
 *
 * 未配置 DASHSCOPE_API_KEY 时启用：不调用大模型，通过关键词意图识别直接调用与
 * SpringAiAgentBrain 相同的工具（知识库检索 / 笔记 / 时间 / 计算），
 * 因此本地无 Key 也能演示完整的「工具调用 + 引用来源」链路，也便于单元测试。
 */
@Component
@Order(100)
public class MockAgentBrain implements AgentBrain {

    private static final Pattern EXPRESSION = Pattern.compile("[0-9][0-9+\\-*/×÷().\\s]*[0-9)]");
    private static final Pattern UUID_PATTERN = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern KB_NAME = Pattern.compile("《([^》]+)》");
    private static final List<String> NOTE_PREFIXES = List.of("帮我记住", "记一下", "记下来", "记录一下", "记录", "记住", "待办", "笔记");

    private final KnowledgeBaseService knowledgeBaseService;
    private final EmbeddingService embeddingService;
    private final AgentNoteService noteService;
    private final AgentTrace trace;
    private final int topK;

    public MockAgentBrain(KnowledgeBaseService knowledgeBaseService,
                          EmbeddingService embeddingService,
                          AgentNoteService noteService,
                          AgentTrace trace,
                          @Value("${rag.top-k:5}") int topK) {
        this.knowledgeBaseService = knowledgeBaseService;
        this.embeddingService = embeddingService;
        this.noteService = noteService;
        this.trace = trace;
        this.topK = topK;
    }

    @Override
    public String name() {
        return "mock";
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public AgentAnswer respond(AgentContext context) {
        String message = context.message().trim();
        UtilityTools utilityTools = new UtilityTools(trace);
        NoteTools noteTools = new NoteTools(context.userId(), noteService, trace);
        KnowledgeTools knowledgeTools = new KnowledgeTools(context.userId(), knowledgeBaseService,
                embeddingService, trace, topK);

        List<String> sections = new ArrayList<>();

        if (containsAny(message, "几点", "时间", "日期", "星期", "今天几号", "time", "date")) {
            sections.add("【当前时间】\n" + utilityTools.currentTime(null));
        }

        String expression = extractExpression(message);
        if (expression != null && containsAny(message, "计算", "算一下", "算一算", "等于", "calculate")) {
            sections.add("【计算结果】\n" + utilityTools.calculate(expression));
        }

        boolean noteIntent = containsAny(message, "笔记", "记一下", "记下来", "记住", "待办", "note");
        if (noteIntent) {
            if (containsAny(message, "删除", "删掉", "delete")) {
                String id = extractUuid(message);
                sections.add("【笔记删除】\n" + (id == null ? "请提供要删除的笔记 ID（UUID）。" : noteTools.deleteNote(id)));
            } else if (containsAny(message, "搜索", "查找", "搜一下", "search", "找一下")) {
                sections.add("【笔记搜索】\n" + noteTools.searchNotes(stripKeyword(message)));
            } else if (containsAny(message, "列出", "所有", "查看", "有哪些", "list")) {
                sections.add("【我的笔记】\n" + noteTools.listNotes());
            } else {
                sections.add("【保存笔记】\n" + noteTools.saveNote(stripNotePrefix(message), null));
            }
        }

        boolean kbIntent = containsAny(message, "知识库", "文档", "资料", "knowledge");
        if (kbIntent && containsAny(message, "有哪些", "列出", "列表", "我的知识库", "哪些知识库")) {
            sections.add("【知识库列表】\n" + knowledgeTools.listKnowledgeBases());
        } else if (kbIntent) {
            sections.add("【知识库检索】\n" + knowledgeTools.searchKnowledgeBase(message, extractKbName(message)));
        }

        if (sections.isEmpty()) {
            String search = knowledgeTools.searchKnowledgeBase(message, null);
            if (search.startsWith("知识库中没有") || search.startsWith("当前用户还没有") || search.startsWith("没有找到")) {
                sections.add("我可以帮你做这些事：\n"
                        + "1. 检索知识库：「知识库里有关于 XXX 的内容吗」\n"
                        + "2. 记录/查询个人笔记：「记一下：明天 10 点开会」「列出我的笔记」\n"
                        + "3. 时间与计算：「现在几点」「计算 (120+30)*0.8」\n\n"
                        + "知识库检索结果：" + search);
            } else {
                sections.add("【知识库检索】\n" + search);
            }
        }

        String answer = "（本地 Mock 模式：未配置 DASHSCOPE_API_KEY，以下内容由规则引擎调用工具生成，未经过大模型）\n\n"
                + String.join("\n\n", sections);
        return new AgentAnswer(answer, "mock");
    }

    private static boolean containsAny(String message, String... keywords) {
        String lower = message.toLowerCase(Locale.ROOT);
        for (String keyword : keywords) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static String extractExpression(String message) {
        Matcher matcher = EXPRESSION.matcher(message);
        String best = null;
        while (matcher.find()) {
            String candidate = matcher.group().trim();
            if (candidate.matches(".*[+\\-*/×÷].*") && (best == null || candidate.length() > best.length())) {
                best = candidate;
            }
        }
        return best;
    }

    private static String extractUuid(String message) {
        Matcher matcher = UUID_PATTERN.matcher(message);
        return matcher.find() ? matcher.group() : null;
    }

    private static String extractKbName(String message) {
        Matcher matcher = KB_NAME.matcher(message);
        return matcher.find() ? matcher.group(1).trim() : null;
    }

    /** 「记一下：明天 10 点开会」→「明天 10 点开会」 */
    private static String stripNotePrefix(String message) {
        String text = message.trim();
        for (String prefix : NOTE_PREFIXES) {
            int index = text.indexOf(prefix);
            if (index >= 0) {
                text = text.substring(index + prefix.length());
                break;
            }
        }
        text = text.replaceFirst("^[：:，,。.\\s]+", "");
        return text.isBlank() ? message.trim() : text.trim();
    }

    /** 「搜索笔记里关于 projectX 的」→「projectX」 */
    private static String stripKeyword(String message) {
        String text = message.trim();
        for (String prefix : List.of("帮我搜索笔记", "搜索笔记", "搜索", "查找", "搜一下", "找一下", "笔记")) {
            if (text.startsWith(prefix)) {
                text = text.substring(prefix.length());
                break;
            }
        }
        text = text.replaceFirst("^[：:，,\\s]*(里|中)?(关于|包含|含有)?[：:，,\\s]*", "");
        text = text.replaceFirst("[的？?。！!，,\\s]+$", "");
        return text.trim();
    }
}
