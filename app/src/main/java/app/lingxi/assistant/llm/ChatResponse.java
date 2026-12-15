package app.lingxi.assistant.llm;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Parsed result of one model turn. */
public final class ChatResponse {
    private final String content;
    private final List<ToolCall> toolCalls;
    private final String finishReason;
    private final long promptTokens;
    private final long promptCacheHitTokens;
    private final long promptCacheMissTokens;

    public ChatResponse(String content, List<ToolCall> toolCalls, String finishReason) {
        this(content, toolCalls, finishReason, -1L, -1L, -1L);
    }

    public ChatResponse(String content, List<ToolCall> toolCalls, String finishReason,
                        long promptTokens, long promptCacheHitTokens, long promptCacheMissTokens) {
        this.content = content == null ? "" : content;
        this.toolCalls = Collections.unmodifiableList(
                new ArrayList<>(toolCalls == null ? new ArrayList<>() : toolCalls));
        this.finishReason = finishReason == null ? "" : finishReason;
        this.promptTokens = promptTokens;
        this.promptCacheHitTokens = promptCacheHitTokens;
        this.promptCacheMissTokens = promptCacheMissTokens;
    }

    public String getContent() {
        return content;
    }

    public List<ToolCall> getToolCalls() {
        return toolCalls;
    }

    public String getFinishReason() {
        return finishReason;
    }

    public long getPromptTokens() {
        return promptTokens;
    }

    /** DeepSeek-compatible cache accounting; -1 means the provider did not return usage. */
    public long getPromptCacheHitTokens() {
        return promptCacheHitTokens;
    }

    public long getPromptCacheMissTokens() {
        return promptCacheMissTokens;
    }

    public boolean hasToolCalls() {
        return !toolCalls.isEmpty();
    }
}
