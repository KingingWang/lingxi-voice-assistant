package app.lingxi.assistant.assistant;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.skills.SkillCatalog;
import app.lingxi.assistant.util.Json;

/** One task's immutable directory and receipts. No manual is written to conversation history. */
final class ManualContext {
    static final String TOOL = "skill_read";

    private SkillCatalog catalog;
    private final Set<SkillCatalog.Entry> included = new HashSet<>();
    private final Set<String> common = new HashSet<>();

    synchronized void initialize(SkillCatalog installed, List<Map<String, Object>> messages) {
        if (catalog == null) catalog = installed;
        String directory = catalog.directory();
        if (directory.isEmpty()) return;
        String inventory = "## 本机可用技能（ID、名称、用途）\n" + directory;
        if (!messages.isEmpty() && "system".equals(messages.get(0).get("role"))) {
            messages.set(0, Messages.text("system", messages.get(0).get("content") + "\n\n" + inventory));
        } else {
            messages.add(0, Messages.text("system", inventory));
        }
    }

    SkillCatalog.Entry match(String packageName) {
        return catalog.match(packageName);
    }

    /** Build a provisional pair without marking it read: the window may change before upload. */
    Read preview(SkillCatalog.Entry entry) {
        Set<String> next = new HashSet<>(common);
        return new Read(entry, entry.manual(next), next);
    }

    String read(String id, String foreground) {
        SkillCatalog.Entry entry = catalog.find(id, foreground);
        if (entry == null) return null;
        if (included.contains(entry)) return "本任务已提供该应用的手册，请参考前面的技能内容。";
        Read result = preview(entry);
        commit(result);
        return result.body;
    }

    void commit(Read read) {
        included.add(read.entry);
        common.addAll(read.common);
    }

    static final class Read {
        final SkillCatalog.Entry entry;
        final String body;
        final Set<String> common;

        Read(SkillCatalog.Entry entry, String body, Set<String> common) {
            this.entry = entry;
            this.body = body;
            this.common = common;
        }

        ToolCall call() {
            return new ToolCall("prefetch-skill-" + entry.id, TOOL, Json.obj("skill_id", entry.id));
        }
    }
}
