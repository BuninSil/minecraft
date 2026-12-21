package dev.buninsil.nexusbuddy.config;

import dev.buninsil.nexusbuddy.BuddyLog;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Properties;

/**
 * Single source of truth for Nexus Buddy settings.
 *
 * The API key and the local bridge token are stored only in the game's config
 * directory. They are never written to source control or diagnostic logs.
 */
public final class NexusConfig {
    public static final String DEFAULT_ENDPOINT = "https://openrouter.ai/api/v1/chat/completions";
    public static final String DEFAULT_MODEL = "openrouter/free";
    public static final int DEFAULT_BRIDGE_PORT = 18765;

    private static final Path AI_FILE = FMLPaths.CONFIGDIR.get().resolve("nexusbuddy.properties");
    private static final Path CLIENT_FILE = FMLPaths.CONFIGDIR.get().resolve("nexusbuddy-client.properties");

    private final Properties ai;
    private final Properties client;

    private NexusConfig(Properties ai, Properties client) {
        this.ai = ai;
        this.client = client;
    }

    public static NexusConfig load() {
        Properties ai = readOrCreate(AI_FILE, () -> {
            Properties p = new Properties();
            p.setProperty("endpoint", DEFAULT_ENDPOINT);
            p.setProperty("model", DEFAULT_MODEL);
            p.setProperty("api_key", "");
            p.setProperty("temperature", "0.15");
            p.setProperty("max_tokens", "1200");
            p.setProperty("request_timeout_ms", "45000");
            p.setProperty("connect_timeout_ms", "12000");
            p.setProperty("retries", "2");
            p.setProperty("rate_limit_ms", "1200");
            p.setProperty("max_steps", "120");
            p.setProperty("work_radius", "48");
            p.setProperty("max_action_ticks", "100");
            p.setProperty("allow_mining", "true");
            p.setProperty("allow_building", "true");
            p.setProperty("allow_containers", "true");
            p.setProperty("allow_crafting", "true");
            p.setProperty("allow_combat", "false");
            p.setProperty("allow_chat", "true");
            p.setProperty("legacy_mob_enabled", "false");
            return p;
        });
        Properties client = readOrCreate(CLIENT_FILE, () -> {
            Properties p = new Properties();
            p.setProperty("pairing_token", newToken());
            p.setProperty("bridge_port", Integer.toString(DEFAULT_BRIDGE_PORT));
            p.setProperty("bridge_bind", "127.0.0.1");
            p.setProperty("auto_start_bridge", "true");
            return p;
        });

        // Repair missing keys in older installations without discarding user values.
        boolean changed = false;
        for (String key : new String[]{"endpoint", "model", "api_key", "temperature", "max_tokens",
                "request_timeout_ms", "connect_timeout_ms", "retries", "rate_limit_ms", "max_steps",
                "work_radius", "max_action_ticks", "allow_mining", "allow_building", "allow_containers",
                "allow_crafting", "allow_combat", "allow_chat", "legacy_mob_enabled"}) {
            if (!ai.containsKey(key)) {
                ai.setProperty(key, defaultValue(key));
                changed = true;
            }
        }
        for (String key : new String[]{"pairing_token", "bridge_port", "bridge_bind", "auto_start_bridge"}) {
            if (!client.containsKey(key) || client.getProperty(key, "").isBlank()) {
                client.setProperty(key, defaultValue(key));
                changed = true;
            }
        }
        if (changed) {
            storeQuietly(AI_FILE, ai, "Nexus Buddy AI provider settings. Keep api_key private.");
            storeQuietly(CLIENT_FILE, client, "Local Nexus Buddy client bridge secret. Do not share.");
        }
        return new NexusConfig(ai, client);
    }

    private static String defaultValue(String key) {
        return switch (key) {
            case "endpoint" -> DEFAULT_ENDPOINT;
            case "model" -> DEFAULT_MODEL;
            case "api_key" -> "";
            case "temperature" -> "0.15";
            case "max_tokens" -> "1200";
            case "request_timeout_ms" -> "45000";
            case "connect_timeout_ms" -> "12000";
            case "retries" -> "2";
            case "rate_limit_ms" -> "1200";
            case "max_steps" -> "120";
            case "work_radius" -> "48";
            case "max_action_ticks" -> "100";
            case "allow_mining", "allow_building", "allow_containers", "allow_crafting", "allow_chat" -> "true";
            case "allow_combat", "legacy_mob_enabled" -> "false";
            case "pairing_token" -> newToken();
            case "bridge_port" -> Integer.toString(DEFAULT_BRIDGE_PORT);
            case "bridge_bind" -> "127.0.0.1";
            case "auto_start_bridge" -> "true";
            default -> "";
        };
    }

    private static Properties readOrCreate(Path file, java.util.function.Supplier<Properties> factory) {
        Properties properties = new Properties();
        try {
            if (Files.notExists(file)) {
                Files.createDirectories(file.getParent());
                storeQuietly(file, factory.get(), "Nexus Buddy configuration.");
            }
            try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
        } catch (IOException error) {
            BuddyLog.error("Could not read configuration file " + file, error);
        }
        return properties;
    }

    private static void storeQuietly(Path file, Properties properties, String comment) {
        try {
            Files.createDirectories(file.getParent());
            try (var writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                properties.store(writer, comment);
            }
        } catch (IOException error) {
            BuddyLog.error("Could not save configuration file " + file, error);
        }
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public String endpoint() { return ai.getProperty("endpoint", DEFAULT_ENDPOINT).trim(); }
    public String model() { return ai.getProperty("model", DEFAULT_MODEL).trim(); }
    public String apiKey() { return ai.getProperty("api_key", "").trim(); }
    public double temperature() { return number("temperature", 0.15); }
    public int maxTokens() { return (int) number("max_tokens", 1200); }
    public int requestTimeoutMs() { return (int) number("request_timeout_ms", 45000); }
    public int connectTimeoutMs() { return (int) number("connect_timeout_ms", 12000); }
    public int retries() { return (int) number("retries", 2); }
    public int rateLimitMs() { return (int) number("rate_limit_ms", 1200); }
    public int maxSteps() { return (int) number("max_steps", 120); }
    public int workRadius() { return (int) number("work_radius", 48); }
    public int maxActionTicks() { return (int) number("max_action_ticks", 100); }
    public boolean allowMining() { return bool("allow_mining"); }
    public boolean allowBuilding() { return bool("allow_building"); }
    public boolean allowContainers() { return bool("allow_containers"); }
    public boolean allowCrafting() { return bool("allow_crafting"); }
    public boolean allowCombat() { return bool("allow_combat"); }
    public boolean allowChat() { return bool("allow_chat"); }
    public boolean legacyMobEnabled() { return bool("legacy_mob_enabled"); }

    public String pairingToken() { return client.getProperty("pairing_token", "").trim(); }
    public int bridgePort() { return (int) number(client, "bridge_port", DEFAULT_BRIDGE_PORT); }
    public String bridgeBind() { return client.getProperty("bridge_bind", "127.0.0.1").trim(); }
    public boolean autoStartBridge() { return bool(client, "auto_start_bridge", true); }

    private double number(String key, double fallback) { return number(ai, key, fallback); }
    private boolean bool(String key) { return bool(ai, key, false); }

    private static double number(Properties properties, String key, double fallback) {
        try { return Double.parseDouble(properties.getProperty(key, Double.toString(fallback)).trim()); }
        catch (NumberFormatException bad) { return fallback; }
    }

    private static boolean bool(Properties properties, String key, boolean fallback) {
        String value = properties.getProperty(key);
        return value == null ? fallback : Boolean.parseBoolean(value.trim());
    }

    /** Updates settings from the control panel and writes them to disk. */
    public synchronized void update(String endpoint, String model, String apiKey, String serverAddress,
                                    String botName, boolean allowMining, boolean allowBuilding,
                                    boolean allowContainers, boolean allowCrafting, boolean allowCombat) {
        if (endpoint != null && !endpoint.isBlank()) ai.setProperty("endpoint", endpoint.trim());
        if (model != null && !model.isBlank()) ai.setProperty("model", model.trim());
        if (apiKey != null) ai.setProperty("api_key", apiKey.trim());
        if (serverAddress != null) ai.setProperty("server_address", serverAddress.trim());
        if (botName != null && !botName.isBlank()) ai.setProperty("bot_name", botName.trim());
        ai.setProperty("allow_mining", Boolean.toString(allowMining));
        ai.setProperty("allow_building", Boolean.toString(allowBuilding));
        ai.setProperty("allow_containers", Boolean.toString(allowContainers));
        ai.setProperty("allow_crafting", Boolean.toString(allowCrafting));
        ai.setProperty("allow_combat", Boolean.toString(allowCombat));
        storeQuietly(AI_FILE, ai, "Nexus Buddy AI provider settings. Keep api_key private.");
    }

    public String serverAddress() { return ai.getProperty("server_address", "").trim(); }
    public String botName() { return ai.getProperty("bot_name", "Nexus").trim(); }

    /** Never call this from a log statement. */
    public String redactedApiKey() {
        String key = apiKey();
        if (key.isEmpty()) return "(not set)";
        return key.length() <= 8 ? "****" : key.substring(0, 4) + "…" + key.substring(key.length() - 4);
    }
}
