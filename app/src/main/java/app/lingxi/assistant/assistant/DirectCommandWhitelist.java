package app.lingxi.assistant.assistant;

import android.content.res.AssetManager;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import app.lingxi.assistant.prompt.PromptAssets;
import app.lingxi.assistant.safety.CommandSafety;

/** Parses the single editable Markdown document that owns every direct Sharjeck command. */
final class DirectCommandWhitelist {
    static final String ASSET = "commands/direct_commands.md";
    private static final int MAX_ENTRIES = 200;
    private static final int MAX_COMMAND_CHARS = 80;

    private DirectCommandWhitelist() { }

    static Map<String, String> load(AssetManager assets) throws IOException {
        return parse(PromptAssets.read(assets, ASSET));
    }

    /**
     * Returns normalized user phrases mapped to the exact command sent to Sharjeck.
     * Invalid, unsafe, duplicate or empty entries fail closed instead of being guessed.
     */
    static Map<String, String> parse(String markdown) {
        if (markdown == null || markdown.trim().isEmpty()) {
            throw new IllegalArgumentException("direct command whitelist is empty");
        }
        Map<String, String> commands = new LinkedHashMap<>();
        for (String rawLine : markdown.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.startsWith("- ")) line = line.substring(2).trim();
            int separator = line.indexOf("=>");
            String phrase = separator < 0 ? line : line.substring(0, separator).trim();
            String command = separator < 0 ? line : line.substring(separator + 2).trim();
            String key = CommandSafety.normalize(phrase);
            if (key.isEmpty() || command.isEmpty()) {
                throw new IllegalArgumentException("direct command whitelist has an empty entry");
            }
            if (command.length() > MAX_COMMAND_CHARS) {
                throw new IllegalArgumentException("direct command whitelist entry is too long");
            }
            if (CommandSafety.isBlocked(command) || ContentRouting.isOperaRequest(command)) {
                throw new IllegalArgumentException("direct command whitelist has an unsafe entry");
            }
            if (commands.put(key, command) != null) {
                throw new IllegalArgumentException("direct command whitelist has a duplicate entry");
            }
            if (commands.size() > MAX_ENTRIES) {
                throw new IllegalArgumentException("direct command whitelist is too large");
            }
        }
        if (commands.isEmpty()) {
            throw new IllegalArgumentException("direct command whitelist has no commands");
        }
        return Collections.unmodifiableMap(commands);
    }
}
