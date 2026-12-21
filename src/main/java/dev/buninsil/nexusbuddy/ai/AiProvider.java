package dev.buninsil.nexusbuddy.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.buninsil.nexusbuddy.BuddyLog;
import dev.buninsil.nexusbuddy.config.NexusConfig;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import javax.net.ssl.SSLException;

/**
 * OpenAI-compatible chat completion client with diagnostics, retries and rate limiting.
 * Model output is always treated as untrusted data by callers.
 */
public final class AiProvider {
    private static final Pattern API_KEY = Pattern.compile("(?i)(sk-or-v1-[A-Za-z0-9_-]+|sk-[A-Za-z0-9_-]{16,})");
    private static final Pattern BEARER = Pattern.compile("(?i)Bearer\\s+[^\\s\\\"]+");
    private static final AtomicLong LAST_REQUEST = new AtomicLong(0L);

    private final NexusConfig config;
    private final HttpClient http;

    public AiProvider(NexusConfig config) {
        this.config = config;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(1000, config.connectTimeoutMs())))
                .version(HttpClient.Version.HTTP_2)
                .build();
    }

    /** Returns raw assistant content. Callers must parse and validate it. */
    public String complete(String systemPrompt, String userPrompt) throws IOException, InterruptedException {
        if (config.apiKey().isEmpty()) {
            throw new IOException("API key is not configured. Open config/nexusbuddy.properties and set api_key.");
        }
        URI endpoint;
        try {
            endpoint = URI.create(config.endpoint());
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid AI endpoint URI: " + safe(invalid.getMessage()), invalid);
        }
        if (!"https".equalsIgnoreCase(endpoint.getScheme())) {
            throw new IOException("AI endpoint must use HTTPS. Current value: " + endpoint.getScheme());
        }

        JsonObject body = new JsonObject();
        body.addProperty("model", config.model());
        body.addProperty("temperature", config.temperature());
        body.addProperty("max_tokens", config.maxTokens());
        JsonArray messages = new JsonArray();
        messages.add(message("system", systemPrompt));
        messages.add(message("user", userPrompt));
        body.add("messages", messages);

        IOException lastFailure = null;
        int attempts = Math.max(1, config.retries() + 1);
        for (int attempt = 1; attempt <= attempts; attempt++) {
            throttle();
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofMillis(Math.max(5000, config.requestTimeoutMs())))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + config.apiKey())
                    .header("HTTP-Referer", "https://github.com/BuninSil/minecraft")
                    .header("X-Title", "Nexus Buddy")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build();
            try {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int status = response.statusCode();
                BuddyLog.info("AI provider attempt " + attempt + "/" + attempts + " returned HTTP " + status
                        + " (model " + config.model() + ")");
                if (status < 200 || status >= 300) {
                    String detail = extractError(response.body());
                    BuddyLog.warn("AI provider HTTP " + status + ": " + truncate(redact(detail), 700));
                    writeDiagnostic("HTTP " + status + " — " + truncate(redact(detail), 500));
                    IOException failure = new IOException("AI provider HTTP " + status + ": " + explain(status, detail) + " [endpoint=" + safe(config.endpoint()) + ", model=" + safe(config.model()) + "]");
                    if (!retryable(status)) throw failure;
                    lastFailure = failure;
                    backoff(attempt);
                    continue;
                }
                String content = extractContent(response.body());
                if (content.isBlank()) throw new IOException("AI provider returned empty content");
                return content;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("AI request interrupted", interrupted);
            } catch (java.net.http.HttpTimeoutException timeout) {
                lastFailure = new IOException("AI request timed out after " + config.requestTimeoutMs() + " ms", timeout);
                BuddyLog.warn("AI request timed out: " + safe(lastFailure.getMessage()));
                writeDiagnostic(lastFailure.getMessage());
                backoff(attempt);
            } catch (IOException network) {
                String diagnosis = diagnose(network);
                lastFailure = new IOException("AI network error: " + diagnosis, network);
                BuddyLog.error("AI network failure: " + diagnosis, network);
                writeDiagnostic(diagnosis);
                // Connection/DNS/TLS failures rarely fix themselves instantly, but one retry
                // helps with transient VPN/DNS races. Timeout/retryable HTTP already loops above.
                if (attempt < Math.min(2, attempts)) backoff(attempt);
                else throw lastFailure;
            } catch (RuntimeException bad) {
                throw new IOException("Could not parse AI response: " + safe(bad.getMessage()), bad);
            }
        }
        throw lastFailure == null ? new IOException("AI request failed") : lastFailure;
    }

    private void throttle() {
        long wait = config.rateLimitMs();
        if (wait <= 0) return;
        long now = System.currentTimeMillis();
        while (true) {
            long previous = LAST_REQUEST.get();
            if (now - previous >= wait) {
                if (LAST_REQUEST.compareAndSet(previous, now)) return;
            } else {
                long sleep = Math.max(1, wait - (now - previous));
                try { Thread.sleep(sleep); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return; }
                now = System.currentTimeMillis();
            }
        }
    }

    private static void backoff(int attempt) {
        long milliseconds = Math.min(5000L, 500L * (1L << Math.min(4, attempt - 1)));
        try { Thread.sleep(milliseconds); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    private static boolean retryable(int status) {
        return status == 408 || status == 425 || status == 429 || status >= 500;
    }

    private static JsonObject message(String role, String content) {
        JsonObject message = new JsonObject();
        message.addProperty("role", role);
        message.addProperty("content", content == null ? "" : content);
        return message;
    }

    private static String extractContent(String responseBody) {
        JsonObject root = JsonParser.parseString(responseBody).getAsJsonObject();
        JsonArray choices = root.getAsJsonArray("choices");
        if (choices == null || choices.isEmpty()) {
            throw new IllegalArgumentException("AI response has no choices: " + truncate(responseBody, 300));
        }
        JsonObject first = choices.get(0).getAsJsonObject();
        JsonObject message = first.getAsJsonObject("message");
        JsonElement content = message == null ? null : message.get("content");
        if (content == null || content.isJsonNull()) return "";
        return content.isJsonPrimitive() ? content.getAsString() : content.toString();
    }

    /** Extracts the first balanced JSON object from an untrusted model reply. */
    public static String extractJsonObject(String raw) {
        if (raw == null) return "";
        String text = raw.trim();
        if (text.startsWith("```")) {
            text = text.replaceFirst("^\\s*```(?:json)?\\s*", "").replaceFirst("\\s*```\\s*$", "");
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) return "";
        return text.substring(start, end + 1);
    }

    private static String extractError(String body) {
        if (body == null || body.isBlank()) return "empty response body";
        try {
            JsonObject root = JsonParser.parseString(body).getAsJsonObject();
            JsonElement error = root.get("error");
            if (error != null && error.isJsonObject()) {
                JsonElement message = error.getAsJsonObject().get("message");
                if (message != null && !message.isJsonNull()) return message.getAsString();
                return error.toString();
            }
            if (error != null) return error.getAsString();
        } catch (RuntimeException ignored) {
            // Fall through to the truncated raw body.
        }
        return truncate(body, 700);
    }

    public static String explain(int status, String detail) {
        String suffix = detail == null || detail.isBlank() ? "" : " Details: " + truncate(redact(detail), 300);
        return switch (status) {
            case 400 -> "provider rejected the request (HTTP 400). Check the model and request format." + suffix;
            case 401 -> "API key was rejected (HTTP 401). Create a new key and set api_key." + suffix;
            case 402 -> "provider requires credits or the free model is unavailable (HTTP 402)." + suffix;
            case 403 -> "provider denied access (HTTP 403). Check key permissions and model availability." + suffix;
            case 404 -> "endpoint or model was not found (HTTP 404)." + suffix;
            case 429 -> "rate limit reached (HTTP 429). Wait and try again." + suffix;
            case 500, 502, 503, 504 -> "provider/server is temporarily unavailable (HTTP " + status + ")." + suffix;
            default -> "provider returned HTTP " + status + "." + suffix;
        };
    }

    public String diagnose(Throwable error) {
        Throwable root = error;
        int depth = 0;
        while (root.getCause() != null && root.getCause() != root && depth++ < 12) root = root.getCause();
        if (root instanceof UnknownHostException) {
            return "DNS could not resolve " + safe(root.getMessage())
                    + ". Check Windows DNS, VPN/proxy and Java network settings.";
        }
        if (root instanceof java.nio.channels.UnresolvedAddressException) {
            return "DNS could not resolve API host (" + safeHost(config.endpoint()) + "). "
                    + "Check internet/DNS/VPN/proxy in Windows and in the Java runtime. "
                    + "Try opening the endpoint host in browser on this PC; if it works, set DNS manually or disable broken VPN/proxy.";
        }
        if (root instanceof ConnectException) {
            return "connection was refused/timed out: " + safe(root.getMessage())
                    + ". Check firewall, VPN/proxy and HTTPS egress from Minecraft's Java runtime.";
        }
        if (root instanceof NoRouteToHostException) return "no network route to the provider: " + safe(root.getMessage());
        if (root instanceof SocketTimeoutException) return "network timeout while connecting or reading the response";
        if (root instanceof SSLException) return "TLS/certificate failure: " + safe(root.getMessage())
                + ". Check system certificates and proxy interception.";
        return root.getClass().getSimpleName() + ": " + safe(root.getMessage());
    }

    private void writeDiagnostic(String message) {
        Path path = FMLPaths.CONFIGDIR.get().resolve("nexusbuddy-errors.log");
        StringBuilder report = new StringBuilder()
                .append('[').append(LocalDateTime.now()).append("] AI provider failure\n")
                .append("Host: ").append(safeHost(config.endpoint())).append('\n')
                .append("Model: ").append(safe(config.model())).append('\n')
                .append("Diagnosis: ").append(redact(message)).append("\n\n");
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, report.toString(), StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException logError) {
            BuddyLog.error("Could not write AI diagnostic file", logError);
        }
    }

    private static String safeHost(String endpoint) {
        try { return String.valueOf(URI.create(endpoint).getHost()); }
        catch (RuntimeException bad) { return "(invalid endpoint)"; }
    }

    public static String redact(String value) {
        if (value == null) return "";
        return BEARER.matcher(API_KEY.matcher(value).replaceAll("[REDACTED_API_KEY]"))
                .replaceAll("Bearer [REDACTED]");
    }

    public static String safe(String value) {
        return truncate(redact(value == null ? "" : value).replaceAll("[\\r\\n]+", " "), 500);
    }

    private static String truncate(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max) + "...";
    }
}
