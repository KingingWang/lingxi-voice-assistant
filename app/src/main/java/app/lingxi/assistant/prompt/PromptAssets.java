package app.lingxi.assistant.prompt;

import android.content.res.AssetManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Reads the Markdown prompt files packaged in the APK. */
public final class PromptAssets {
    public static final String SYSTEM_PROMPT = "prompts/system_prompt.md";
    public static final String SHARJECK_CAPABILITIES = "prompts/sharjeck_capabilities.md";

    private PromptAssets() {
    }

    public static String read(AssetManager assets, String assetPath) throws IOException {
        if (assets == null) {
            throw new IOException("AssetManager is unavailable");
        }
        try (InputStream input = assets.open(assetPath)) {
            return read(input);
        }
    }

    public static String read(InputStream input) throws IOException {
        if (input == null) {
            throw new IOException("Prompt input is unavailable");
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8_192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            output.write(buffer, 0, count);
        }
        String text = new String(output.toByteArray(), StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        text = text.trim();
        if (text.isEmpty()) {
            throw new IOException("Prompt file is empty");
        }
        return text;
    }
}
