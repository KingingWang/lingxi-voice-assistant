package app.lingxi.assistant.assistant;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.llm.ToolSpec;
import app.lingxi.assistant.mcp.McpClient;
import app.lingxi.assistant.mcp.McpConfig;
import app.lingxi.assistant.mcp.McpTool;
import app.lingxi.assistant.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Freezes every configured, allowed and safely describable MCP tool for one task.
 * Discovery is independent of the utterance; actual calls are authorized separately.
 */
final class RemoteTools {
    private static final long CACHE_TTL_MS = 60_000L;
    private static final long DISCOVERY_BUDGET_MS = 3_000L;
    private static final long DISCOVERY_RESERVE_MS = 2_000L;
    private static final long MIN_ENDPOINT_BUDGET_MS = 250L;
    private static final int MAX_DESCRIPTION_CHARS = 1500;
    private static final int MAX_SCHEMA_CHARS = 4000;
    private static final int MAX_ALIAS_CHARS = 64;
    private static final int ALIAS_HASH_CHARS = 12;

    private final Map<String, CachedEndpoint> cache = new LinkedHashMap<>();
    private String revision = "";
    private String lastSummary = "";
    private LongSupplier nanoClock = System::nanoTime;

    /** Test seam only; production uses the monotonic JVM clock. */
    void setNanoClockForTest(LongSupplier clock) {
        nanoClock = clock == null ? System::nanoTime : clock;
    }

    interface Endpoint {
        List<McpTool> listTools(CancelToken token, long timeoutMs) throws IOException;

        boolean isLastListComplete();
    }

    interface EndpointFactory {
        Endpoint create(McpConfig endpoint);
    }

    private EndpointFactory endpointFactory = this::productionEndpoint;

    private Endpoint productionEndpoint(McpConfig endpoint) {
        return new Endpoint() {
            private final McpClient client = new McpClient(endpoint);

            @Override public List<McpTool> listTools(CancelToken token, long timeoutMs)
                    throws IOException {
                return client.listTools(token, timeoutMs);
            }

            @Override public boolean isLastListComplete() {
                return client.isLastListComplete();
            }
        };
    }

    /** Test seam only; no remote schema or user text is stored by the factory. */
    void setEndpointFactoryForTest(EndpointFactory factory) {
        endpointFactory = factory == null ? this::productionEndpoint : factory;
    }

    Map<String, McpTool> discover(TaskSession task, String user) {
        return discover(task);
    }

    /** Resolves declarations once per task; never sends the utterance to an endpoint. */
    Map<String, McpTool> discover(TaskSession task) {
        lastSummary = "";
        Map<String, McpTool> result = new LinkedHashMap<>();
        String config = task.settings.mcp;
        long now = task.clock.getAsLong();
        if (!config.equals(revision)) {
            cache.clear();
            revision = config;
        }
        if (config.isEmpty()) return result;
        if (!AppSettings.validationError("", "", "", config, Collections.emptyMap()).isEmpty()) {
            lastSummary = "mcp_discovery reason=config_invalid";
            return result;
        }
        List<McpConfig> endpoints;
        try {
            endpoints = deduplicate(McpConfig.parseList(config));
        } catch (IllegalArgumentException error) {
            lastSummary = "mcp_discovery reason=config_invalid";
            return result;
        }

        AliasPlan aliases = new AliasPlan(endpoints);
        int declared = 0;
        for (McpConfig endpoint : endpoints) declared += endpoint.getAllowedTools().size();
        long deadlineNs = nanoClock.getAsLong() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L,
                Math.min(DISCOVERY_BUDGET_MS, task.remaining() - DISCOVERY_RESERVE_MS)));
        List<McpConfig> pending = new ArrayList<>();
        for (McpConfig endpoint : endpoints) {
            if (findCached(endpoint, now) == null) pending.add(endpoint);
        }

        Map<McpConfig, Map<String, ToolSpec>> verified = new LinkedHashMap<>();
        int missing = 0;
        int blocked = 0;
        String stopReason = "";
        for (McpConfig endpoint : endpoints) {
            task.check();
            CachedEndpoint cached = findCached(endpoint, now);
            if (cached != null) {
                verified.put(endpoint, cached.specs);
                continue;
            }
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - nanoClock.getAsLong());
            long shareMs = pending.isEmpty() ? 0L : remainingMs / pending.size();
            pending.remove(endpoint);
            if (shareMs < MIN_ENDPOINT_BUDGET_MS) {
                stopReason = "budget_exhausted";
                missing += endpoint.getAllowedTools().size();
                continue;
            }
            Endpoint server = endpointFactory.create(endpoint);
            Map<String, ToolSpec> specs = new LinkedHashMap<>();
            boolean complete = false;
            try {
                for (McpTool tool : server.listTools(task.token, shareMs)) {
                    if (!endpoint.isToolAllowed(tool.getRemoteName())) continue;
                    ToolSpec spec = tool.toToolSpec();
                    if (!ToolSafety.isMcpToolAllowed(tool.getRemoteName(), tool.getDescription())
                            || tool.getDescription().length() > MAX_DESCRIPTION_CHARS
                            || Json.write(spec.getParameters()).length() > MAX_SCHEMA_CHARS) {
                        blocked++;
                        continue;
                    }
                    specs.put(tool.getRemoteName(), spec);
                }
                complete = server.isLastListComplete();
            } catch (IOException | IllegalArgumentException unavailable) {
                // A failed endpoint yields no trustworthy schema. Never cache its empty set.
                missing += endpoint.getAllowedTools().size();
                stopReason = "endpoint_unavailable";
                continue;
            }
            if (complete) {
                cache.put(cacheKey(endpoint), new CachedEndpoint(specs, now));
            } else {
                stopReason = "incomplete_pagination";
            }
            verified.put(endpoint, specs);
            for (String allowed : endpoint.getAllowedTools()) {
                if (!specs.containsKey(allowed)) missing++;
            }
        }

        // One task-bound client per endpoint keeps the negotiated session shared by all of
        // that endpoint's frozen tools without retaining a client or connection across tasks.
        Map<McpConfig, McpClient> taskClients = new LinkedHashMap<>();
        for (McpConfig endpoint : endpoints) {
            Map<String, ToolSpec> specs = verified.get(endpoint);
            if (specs == null) continue;
            for (String remoteName : endpoint.getAllowedTools()) {
                ToolSpec spec = specs.get(remoteName);
                if (spec == null) continue;
                String publicName = aliases.alias(endpoint, remoteName);
                if (publicName == null || result.containsKey(publicName)) {
                    if (publicName != null) {
                        result.remove(publicName);
                        aliases.block(publicName);
                    }
                    blocked++;
                    continue;
                }
                McpClient client = taskClients.get(endpoint);
                if (client == null) {
                    client = new McpClient(endpoint);
                    taskClients.put(endpoint, client);
                }
                result.put(publicName, new McpTool(client, remoteName,
                        spec.getDescription(), spec.getParameters(), publicName));
            }
        }

        Map<String, McpTool> sorted = new LinkedHashMap<>();
        List<String> names = new ArrayList<>(result.keySet());
        Collections.sort(names);
        for (String name : names) sorted.put(name, result.get(name));
        lastSummary = "mcp_discovery configured=" + endpoints.size()
                + " declared=" + declared
                + " missing=" + missing
                + " blocked=" + blocked
                + (stopReason.isEmpty() ? "" : " reason=" + stopReason);
        return sorted;
    }

    String lastSummary() { return lastSummary; }

    /** Precomputed deterministic aliases; an offline endpoint never shifts the others. */
    private static final class AliasPlan {
        private final Map<String, String> assigned = new LinkedHashMap<>();
        private final Set<String> blocked = new LinkedHashSet<>();

        AliasPlan(List<McpConfig> endpoints) {
            Map<String, Integer> baseCounts = new LinkedHashMap<>();
            Map<String, String> bases = new LinkedHashMap<>();
            for (McpConfig endpoint : endpoints) {
                for (String remote : endpoint.getAllowedTools()) {
                    String key = aliasIdentity(endpoint, remote);
                    String base = McpClient.localToolName(endpoint, remote);
                    bases.put(key, base);
                    Integer count = baseCounts.get(base);
                    baseCounts.put(base, count == null ? 1 : count + 1);
                }
            }
            Set<String> used = new LinkedHashSet<>();
            for (Map.Entry<String, String> entry : bases.entrySet()) {
                String base = entry.getValue();
                Integer count = baseCounts.get(base);
                String candidate = count != null && count == 1 && base.length() <= MAX_ALIAS_CHARS
                        ? base : hashedAlias(entry.getKey(), base);
                if (candidate.length() > MAX_ALIAS_CHARS || !used.add(candidate)) {
                    blocked.add(base);
                    if (!candidate.equals(base)) blocked.add(candidate);
                    continue;
                }
                assigned.put(entry.getKey(), candidate);
            }
        }

        String alias(McpConfig endpoint, String remote) {
            String base = McpClient.localToolName(endpoint, remote);
            if (blocked.contains(base)) return null;
            String value = assigned.get(aliasIdentity(endpoint, remote));
            return value != null && blocked.contains(value) ? null : value;
        }

        void block(String publicName) { blocked.add(publicName); }
    }

    private static String hashedAlias(String identity, String base) {
        String trimmed = base.length() > MAX_ALIAS_CHARS - ALIAS_HASH_CHARS - 1
                ? base.substring(0, MAX_ALIAS_CHARS - ALIAS_HASH_CHARS - 1) : base;
        while (trimmed.endsWith("_")) trimmed = trimmed.substring(0, trimmed.length() - 1);
        return trimmed + "_" + sha256Prefix(identity);
    }

    private static String sha256Prefix(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < ALIAS_HASH_CHARS / 2; i++) {
                out.append(String.format("%02x", digest[i]));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static String endpointKey(McpConfig endpoint) {
        return endpoint.getName() + "\n" + endpoint.getUrl() + "\n"
                + endpoint.getBearerToken() + "\n"
                + String.join(",", endpoint.getAllowedTools());
    }

    /** Public aliases never depend on credentials and cannot collide through concatenation. */
    private static String aliasIdentity(McpConfig endpoint, String remote) {
        return lengthPrefixed(endpoint.getName())
                + lengthPrefixed(normalizedAddress(endpoint.getUrl()))
                + lengthPrefixed(remote);
    }

    private static String normalizedAddress(String value) {
        String normalized = value == null ? "" : value.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.toLowerCase(Locale.ROOT);
    }

    private static String lengthPrefixed(String value) {
        String safe = value == null ? "" : value;
        return safe.length() + ":" + safe;
    }

    private static String cacheKey(McpConfig endpoint) {
        // Hash the complete identity. The visible suffix is only for in-process diagnostics
        // and never contains the token, URL, allowed list or user text.
        return sha256Prefix(endpointKey(endpoint)) + "_" + sanitizeSuffix(endpoint.getName());
    }

    private static String sanitizeSuffix(String name) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; name != null && i < name.length() && out.length() < 24; i++) {
            char c = name.charAt(i);
            if (c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_') out.append(c);
            else if (c >= 'A' && c <= 'Z') out.append((char) (c - 'A' + 'a'));
        }
        return out.length() == 0 ? "endpoint" : out.toString();
    }

    private static List<McpConfig> deduplicate(List<McpConfig> endpoints) {
        Map<String, McpConfig> unique = new LinkedHashMap<>();
        for (McpConfig endpoint : endpoints) {
            String key = endpointKey(endpoint);
            if (unique.containsKey(key) && !unique.get(key).getName().equals(endpoint.getName())) {
                throw new IllegalArgumentException("duplicate MCP endpoint identity");
            }
            unique.put(key, endpoint);
        }
        return new ArrayList<>(unique.values());
    }

    private CachedEndpoint findCached(McpConfig endpoint, long now) {
        CachedEndpoint cached = cache.get(cacheKey(endpoint));
        return cached != null && now - cached.fetchedAt < CACHE_TTL_MS ? cached : null;
    }

    private static final class CachedEndpoint {
        final Map<String, ToolSpec> specs;
        final long fetchedAt;

        CachedEndpoint(Map<String, ToolSpec> specs, long fetchedAt) {
            this.specs = Collections.unmodifiableMap(new LinkedHashMap<>(specs));
            this.fetchedAt = fetchedAt;
        }
    }
}
