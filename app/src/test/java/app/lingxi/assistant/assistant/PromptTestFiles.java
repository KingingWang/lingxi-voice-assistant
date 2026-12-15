package app.lingxi.assistant.assistant;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import app.lingxi.assistant.prompt.PromptAssets;

/** Reads the real Markdown sources so prompt edits are covered by local unit tests. */
final class PromptTestFiles {
    private PromptTestFiles() {
    }

    static String read(String assetPath) {
        Path current = Paths.get("").toAbsolutePath();
        while (current != null) {
            Path candidate = current.resolve("app/src/main/assets").resolve(assetPath);
            if (Files.isRegularFile(candidate)) {
                try (InputStream input = Files.newInputStream(candidate)) {
                    return PromptAssets.read(input);
                } catch (IOException e) {
                    throw new AssertionError("cannot read prompt asset: " + candidate, e);
                }
            }
            current = current.getParent();
        }
        throw new AssertionError("prompt asset not found: " + assetPath);
    }

    static String systemPrompt() {
        return AssistantPrompt.build(
                read(PromptAssets.SYSTEM_PROMPT),
                read(PromptAssets.SHARJECK_CAPABILITIES),
                "影视仓",
                "喜欢京剧");
    }
}
