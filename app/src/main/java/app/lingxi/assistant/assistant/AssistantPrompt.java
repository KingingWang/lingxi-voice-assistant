package app.lingxi.assistant.assistant;

/** Renders the Markdown system prompt with the dynamic per-request sections. */
final class AssistantPrompt {
    static final String SHARJECK_CAPABILITIES = "{{SHARJECK_CAPABILITIES}}";
    static final String INSTALLED_APPS = "{{INSTALLED_APPS}}";
    static final String MEMORY = "{{MEMORY}}";

    private AssistantPrompt() { }

    static String build(String systemTemplate, String sharjeckCapabilities,
                        String installedApps, String memory) {
        if (systemTemplate == null || systemTemplate.trim().isEmpty()) {
            throw new IllegalArgumentException("system prompt template is empty");
        }
        if (sharjeckCapabilities == null || sharjeckCapabilities.trim().isEmpty()) {
            throw new IllegalArgumentException("Sharjeck capability prompt is empty");
        }
        String prompt = replaceRequired(systemTemplate, SHARJECK_CAPABILITIES,
                sharjeckCapabilities.trim());
        prompt = replaceRequired(prompt, INSTALLED_APPS,
                installedApps == null || installedApps.trim().isEmpty()
                        ? "未读取" : installedApps.trim());
        return replaceRequired(prompt, MEMORY,
                memory == null || memory.trim().isEmpty() ? "无" : memory.trim());
    }

    private static String replaceRequired(String template, String placeholder, String value) {
        int first = template.indexOf(placeholder);
        if (first < 0) {
            throw new IllegalArgumentException("system prompt is missing " + placeholder);
        }
        if (template.indexOf(placeholder, first + placeholder.length()) >= 0) {
            throw new IllegalArgumentException("system prompt repeats " + placeholder);
        }
        return template.replace(placeholder, value);
    }
}
