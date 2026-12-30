package com.ai.kb.agent.tool;

import com.ai.kb.agent.AgentTrace;
import com.ai.kb.entity.AgentNote;
import com.ai.kb.service.AgentNoteService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 个人笔记工具：让 Agent 具备「记忆」——把用户交代的事项落库，之后可按关键词检索。
 *
 * 工具实例按请求创建并绑定 userId，只能读写该用户自己的笔记。
 */
@Slf4j
public class NoteTools {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final UUID userId;
    private final AgentNoteService noteService;
    private final AgentTrace trace;

    public NoteTools(UUID userId, AgentNoteService noteService, AgentTrace trace) {
        this.userId = userId;
        this.noteService = noteService;
        this.trace = trace;
    }

    @Tool(name = "save_note", description = "保存一条个人笔记。当用户说「记一下 / 帮我记住 / 记录一下 / 待办」时调用。")
    public String saveNote(
            @ToolParam(description = "笔记内容") String content,
            @ToolParam(description = "可选：逗号分隔的标签，如 工作,待办", required = false) String tags) {
        long start = System.currentTimeMillis();
        String output;
        try {
            AgentNote note = noteService.create(userId, content, tags);
            output = "已保存笔记 id=" + note.getId() + "：" + note.getContent();
        } catch (Exception e) {
            output = "保存失败: " + e.getMessage();
        }
        trace.addStep("save_note", "content=" + content, output, System.currentTimeMillis() - start);
        return output;
    }

    @Tool(name = "search_notes", description = "按关键词搜索当前用户的个人笔记，返回匹配的笔记列表。")
    public String searchNotes(@ToolParam(description = "搜索关键词") String keyword) {
        long start = System.currentTimeMillis();
        List<AgentNote> notes = noteService.search(userId, keyword);
        String output = format(notes, "没有找到包含「" + keyword + "」的笔记。");
        trace.addStep("search_notes", "keyword=" + keyword, output, System.currentTimeMillis() - start);
        return output;
    }

    @Tool(name = "list_notes", description = "列出当前用户最近的个人笔记（最多 20 条）。")
    public String listNotes() {
        long start = System.currentTimeMillis();
        List<AgentNote> notes = noteService.list(userId);
        String output = format(notes, "还没有任何笔记。");
        trace.addStep("list_notes", "{}", output, System.currentTimeMillis() - start);
        return output;
    }

    @Tool(name = "delete_note", description = "按笔记 ID 删除一条个人笔记。删除前应先通过 search_notes / list_notes 确认 ID。")
    public String deleteNote(@ToolParam(description = "笔记 ID（UUID）") String noteId) {
        long start = System.currentTimeMillis();
        String output;
        try {
            boolean deleted = noteService.delete(userId, UUID.fromString(noteId.trim()));
            output = deleted ? "已删除笔记 " + noteId : "未找到该笔记（可能不存在或不属于当前用户）: " + noteId;
        } catch (IllegalArgumentException e) {
            output = "笔记 ID 格式不正确: " + noteId;
        }
        trace.addStep("delete_note", "id=" + noteId, output, System.currentTimeMillis() - start);
        return output;
    }

    private static String format(List<AgentNote> notes, String emptyMessage) {
        if (notes.isEmpty()) {
            return emptyMessage;
        }
        return notes.stream().limit(20)
                .map(n -> "- [" + n.getId() + "] "
                        + (n.getCreatedAt() == null ? "" : n.getCreatedAt().format(DATE) + " ")
                        + n.getContent()
                        + (n.getTags() == null ? "" : " #" + n.getTags()))
                .collect(Collectors.joining("\n"));
    }
}
