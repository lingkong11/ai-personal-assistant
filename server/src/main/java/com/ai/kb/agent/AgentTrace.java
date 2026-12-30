package com.ai.kb.agent;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Agent 工具调用轨迹收集器（ThreadLocal）。
 *
 * Agent 的调用链是同步的：Controller 线程 → AgentBrain → ChatClient → @Tool 方法，
 * 工具在同线程内执行，因此可以把「工具调用步骤」和「检索来源」记录到 ThreadLocal，
 * 请求结束时由 AgentService 取走并持久化。
 *
 * 注意：如果未来改为 WebFlux / 流式（工具可能在别的线程执行），需改为显式传递上下文对象。
 */
@Component
public class AgentTrace {

    private static final ThreadLocal<List<ToolStep>> STEPS = ThreadLocal.withInitial(ArrayList::new);
    private static final ThreadLocal<List<SourceRef>> SOURCES = ThreadLocal.withInitial(ArrayList::new);

    public void addStep(String tool, String input, String output, long durationMs) {
        String clipped = output == null ? "" : (output.length() > 2000 ? output.substring(0, 2000) + "…" : output);
        STEPS.get().add(new ToolStep(tool, input, clipped, durationMs));
    }

    public void addSources(List<SourceRef> refs) {
        if (refs == null || refs.isEmpty()) {
            return;
        }
        SOURCES.get().addAll(refs);
    }

    public List<ToolStep> steps() {
        return new ArrayList<>(STEPS.get());
    }

    public List<SourceRef> sources() {
        return new ArrayList<>(SOURCES.get());
    }

    public void clear() {
        STEPS.remove();
        SOURCES.remove();
    }

    /** 一次工具调用 */
    public record ToolStep(String tool, String input, String output, long durationMs) {}

    /** 知识库检索命中的来源片段 */
    public record SourceRef(String title, String content, double score) {}
}
