package com.selfhealing.cicd.ai;

import java.time.Duration;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.io.JsonEOFException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfhealing.cicd.rca.RepairStrategy;
import com.selfhealing.cicd.repair.PatchProposal;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

@Service
public class LLMService {

    private static final String OPENROUTER_URL = "https://openrouter.ai/api/v1/chat/completions";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Logger LOGGER = LoggerFactory.getLogger(LLMService.class);
    // Mirrors the fields PatchParser requires; the parser remains the authority on validity.
    private static final Map<String, Object> PATCH_SCHEMA = Map.of(
            "type", "object",
            "additionalProperties", false,
            "required", List.of("success", "strategy", "summary", "filePath", "replacementContent", "explanation"),
            "properties", Map.of(
                    "success", Map.of("type", "boolean"),
                    "strategy", Map.of("type", "string",
                            "enum", Arrays.stream(RepairStrategy.values()).map(Enum::name).toList()),
                    "summary", Map.of("type", "string"),
                    "filePath", Map.of("type", "string"),
                    "replacementContent", Map.of("type", "string"),
                    "explanation", Map.of("type", "string")));

    static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(90);
    private static final int MAX_RESPONSE_BYTES = 2_000_000;
    private static final int PATCH_RESPONSE_MAX_TOKENS = 16_384;
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "openrouter-deadline");
        thread.setDaemon(true);
        return thread;
    });

    private final RestClient client;
    private final String apiKey;
    private final String model;
    private final PatchParser patchParser;
    private final Duration requestTimeout;

    @Autowired
    public LLMService(
            RestClient.Builder clientBuilder,
            @Value("${openrouter.api-key:}") String apiKey,
            @Value("${openrouter.model:}") String model,
            @Value("${self-healing.llm-timeout-seconds:90}") long requestTimeoutSeconds) {
        this(defaultClient(clientBuilder, Duration.ofSeconds(requestTimeoutSeconds)),
                resolveSetting(apiKey, "OPENROUTER_API_KEY"),
                resolveSetting(model, "OPENROUTER_MODEL"), new PatchParser(), Duration.ofSeconds(requestTimeoutSeconds));
        LOGGER.info("OpenRouter selected model: {}; API key configured: {}.",
                selectedModelForDiagnostics(), !isBlank(this.apiKey));
    }

    public LLMService(RestClient.Builder clientBuilder, String apiKey, String model) {
        this(clientBuilder, apiKey, model, DEFAULT_REQUEST_TIMEOUT.toSeconds());
    }

    public LLMService(RestClient client, String apiKey, String model, PatchParser patchParser) {
        this(client, apiKey, model, patchParser, DEFAULT_REQUEST_TIMEOUT);
    }

    public LLMService(RestClient client, String apiKey, String model, PatchParser patchParser,
            Duration requestTimeout) {
        this.client = client;
        this.apiKey = apiKey;
        this.model = model;
        this.patchParser = patchParser;
        this.requestTimeout = requestTimeout;
    }

    public PatchProposal propose(String prompt) {
        if (isBlank(apiKey)) {
            throw new LLMConfigurationException("OpenRouter API key is not configured.");
        }
        if (isBlank(model)) {
            throw new LLMConfigurationException("OpenRouter model is not configured.");
        }
        if (isBlank(prompt)) {
            throw new LLMConfigurationException("Repair prompt is required.");
        }
        LOGGER.info("Sending OpenRouter request using model {} (prompt_chars={}, max_completion_tokens={}).",
                selectedModelForDiagnostics(), prompt.length(), PATCH_RESPONSE_MAX_TOKENS);
        long started = System.nanoTime();
        long deadline = started + requestTimeout.toNanos();
        try {
            String response;
            try {
                response = send(prompt, true, deadline);
            } catch (RestClientResponseException exception) {
                if (!isStructuredOutputUnsupported(exception)) {
                    throw exception;
                }
                // Not every model or provider supports structured outputs; the strict parser still applies.
                LOGGER.info("OpenRouter provider rejected structured output (status={}); retrying once without it.",
                        exception.getStatusCode().value());
                response = send(prompt, false, deadline);
            }
            ProviderReply reply = extractContent(response, prompt.length());
            LOGGER.info("OpenRouter response from {} received in {} ms.", reply.servedModel(),
                    Duration.ofNanos(System.nanoTime() - started).toMillis());
            try {
                return patchParser.parse(reply.content());
            } catch (PatchParser.PatchValidationException exception) {
                throw new InvalidProposalException("OpenRouter returned an invalid patch proposal from "
                        + reply.servedModel() + " (" + reply.diagnostics() + "): "
                        + safePatchDiagnostic(exception.getMessage()), exception);
            }
        } catch (RestClientResponseException exception) {
            logProviderFailure(exception);
            throw new LLMServiceException(httpFailureMessage(exception.getStatusCode().value()), exception);
        } catch (ResourceAccessException exception) {
            throw new LLMServiceException("OpenRouter request timed out or was unreachable.", exception);
        } catch (LLMServiceException exception) {
            throw exception;
        } catch (PatchParser.PatchValidationException exception) {
            throw new InvalidProposalException("OpenRouter returned an invalid patch proposal: "
                    + safePatchDiagnostic(exception.getMessage()), exception);
        } catch (RuntimeException exception) {
            throw new LLMServiceException("OpenRouter response could not be processed.", exception);
        }
    }

    public ConfigurationStatus configurationStatus() {
        return new ConfigurationStatus(!isBlank(apiKey), !isBlank(model), selectedModelForDiagnostics());
    }

    private String selectedModelForDiagnostics() {
        return isBlank(model) ? "not configured" : sanitizeDiagnostic(model, apiKey, 120);
    }

    private String send(String prompt, boolean structuredOutput, long deadline) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", model);
        request.put("max_completion_tokens", PATCH_RESPONSE_MAX_TOKENS);
        request.put("messages", List.of(
                Map.of("role", "system", "content", "Return only a structured JSON patch proposal."),
                Map.of("role", "user", "content", prompt)));
        if (structuredOutput) {
            request.put("response_format", Map.of("type", "json_schema", "json_schema",
                    Map.of("name", "patch_proposal", "strict", true, "schema", PATCH_SCHEMA)));
            // Route only to providers that honour response_format instead of silently ignoring it.
            request.put("provider", Map.of("require_parameters", true));
        }
        return client.post()
                .uri(OPENROUTER_URL)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + apiKey)
                .body(request)
                .exchange((httpRequest, response) -> {
                    // OpenRouter keeps slow requests alive by streaming whitespace, which resets per-read
                    // socket timeouts indefinitely. Closing the response at the deadline bounds the whole call.
                    long remaining = deadline - System.nanoTime();
                    ScheduledFuture<?> watchdog = WATCHDOG.schedule(response::close, Math.max(0, remaining),
                            TimeUnit.NANOSECONDS);
                    byte[] body;
                    try {
                        body = readBounded(response.getBody());
                    } catch (IOException exception) {
                        if (watchdog.isDone()) {
                            throw timeout();
                        }
                        throw exception;
                    } finally {
                        watchdog.cancel(false);
                    }
                    if (System.nanoTime() > deadline) {
                        throw timeout();
                    }
                    if (response.getStatusCode().isError()) {
                        throw new RestClientResponseException("OpenRouter request failed", response.getStatusCode(),
                                response.getStatusText(), response.getHeaders(), body, StandardCharsets.UTF_8);
                    }
                    return new String(body, StandardCharsets.UTF_8);
                });
    }

    private byte[] readBounded(InputStream body) throws IOException {
        byte[] content = body.readNBytes(MAX_RESPONSE_BYTES + 1);
        if (content.length > MAX_RESPONSE_BYTES) {
            throw new InvalidProposalException("OpenRouter response exceeded the maximum allowed size.");
        }
        return content;
    }

    private LLMServiceException timeout() {
        return new LLMServiceException("OpenRouter did not return a complete response within "
                + requestTimeout.toSeconds() + " seconds, so no patch was generated. Free models can be slow; "
                + "try again or configure a faster model.");
    }

    private ProviderReply extractContent(String response, int promptChars) {
        if (isBlank(response)) {
            String diagnostics = "prompt_tokens=unreported, completion_tokens=unreported, prompt_chars="
                    + promptChars + ", response_chars=0";
            throw new InvalidProposalException("OpenRouter returned an empty response (" + diagnostics + ").");
        }
        int responseBodyChars = response.length();
        try {
            JsonNode root = OBJECT_MAPPER.readTree(response);
            String servedModel = root.path("model").isTextual()
                    ? sanitizeDiagnostic(root.path("model").asText(), apiKey, 80)
                    : "an unknown model";
            JsonNode choices = root.path("choices");
            JsonNode choice = choices.isArray() && !choices.isEmpty() ? choices.get(0) : null;
            JsonNode message = choice == null ? null : choice.path("message");
            String finishReason = choice == null ? "" : choice.path("finish_reason").asText();
            JsonNode content = message == null ? null : message.path("content");
            String contentText = content != null && content.isTextual() ? content.asText() : "";
            String diagnostics = responseDiagnostics(root, finishReason, promptChars, contentText.length());
            if ("length".equals(finishReason)) {
                LOGGER.warn("OpenRouter truncated completion from {} ({}; max_completion_tokens={}).",
                        servedModel, diagnostics, PATCH_RESPONSE_MAX_TOKENS);
                throw new InvalidProposalException("OpenRouter response from " + servedModel
                        + " was truncated before the patch was complete (" + diagnostics
                        + ", max_completion_tokens=" + PATCH_RESPONSE_MAX_TOKENS + "); no patch was applied.");
            }
            LOGGER.info("OpenRouter output from {}: {}.", servedModel, diagnostics);
            if (message != null && message.path("refusal").isTextual() && !message.path("refusal").asText().isBlank()) {
                throw new InvalidProposalException("OpenRouter model " + servedModel
                        + " refused to propose a patch (" + diagnostics + ").");
            }
            if (!finishReason.isBlank() && !"stop".equals(finishReason)) {
                throw new InvalidProposalException("OpenRouter response from " + servedModel
                        + " did not complete normally (" + diagnostics + "); no patch was applied.");
            }
            if (contentText.isBlank()) {
                throw new InvalidProposalException("OpenRouter response did not contain proposal content ("
                        + diagnostics + ").");
            }
            return new ProviderReply(contentText, servedModel, diagnostics);
        } catch (LLMServiceException exception) {
            throw exception;
        } catch (JsonEOFException exception) {
            String diagnostics = "prompt_tokens=unreported, completion_tokens=unreported, prompt_chars="
                    + promptChars + ", response_body_chars=" + responseBodyChars;
            LOGGER.warn("OpenRouter response envelope ended prematurely ({}).", diagnostics);
            throw new InvalidProposalException("OpenRouter response envelope ended before completion ("
                    + diagnostics + "); no patch was applied.", exception);
        } catch (JsonProcessingException exception) {
            String diagnostics = "prompt_tokens=unreported, completion_tokens=unreported, prompt_chars="
                    + promptChars + ", response_body_chars=" + responseBodyChars;
            LOGGER.warn("OpenRouter returned a malformed response envelope ({}).", diagnostics);
            throw new InvalidProposalException("OpenRouter returned a malformed response envelope ("
                    + diagnostics + "); no patch was applied.", exception);
        } catch (Exception exception) {
            throw new InvalidProposalException("OpenRouter response could not be processed (prompt_chars="
                    + promptChars + ", response_body_chars=" + responseBodyChars + "); no patch was applied.",
                    exception);
        }
    }

    private String responseDiagnostics(JsonNode root, String finishReason, int promptChars, int responseChars) {
        String normalizedFinishReason = isBlank(finishReason)
                ? "unreported" : sanitizeDiagnostic(finishReason, apiKey, 40);
        return "finish_reason=" + normalizedFinishReason
                + ", prompt_tokens=" + usageTokenCount(root, "prompt_tokens")
                + ", completion_tokens=" + usageTokenCount(root, "completion_tokens")
                + ", prompt_chars=" + promptChars
                + ", response_chars=" + responseChars;
    }

    private String usageTokenCount(JsonNode root, String field) {
        JsonNode value = root.path("usage").path(field);
        return value.isIntegralNumber() && value.canConvertToInt() ? Integer.toString(value.asInt()) : "unreported";
    }

    private boolean isStructuredOutputUnsupported(RestClientResponseException exception) {
        int status = exception.getStatusCode().value();
        if (status != 400 && status != 404) {
            return false;
        }
        ProviderError error = providerError(exception.getResponseBodyAsString(), apiKey);
        String details = (error.code() + " " + error.message()).toLowerCase(Locale.ROOT);
        return details.contains("requested parameters")
                || details.contains("response_format")
                || details.contains("json_schema")
                || details.contains("structured output")
                || details.contains("unsupported parameter")
                || details.contains("require_parameters");
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String resolveSetting(String configuredValue, String key) {
        String environmentValue = System.getenv(key);
        if (!isBlankValue(environmentValue)) {
            return selectSetting(configuredValue, environmentValue, "");
        }
        String dotenvValue = readDotenvSetting(key);
        return selectSetting(configuredValue, environmentValue, dotenvValue);
    }

    static String selectSetting(String configuredValue, String environmentValue, String dotenvValue) {
        if (!isBlankValue(environmentValue)) {
            return environmentValue.trim();
        }
        if (!isBlankValue(dotenvValue)) {
            return dotenvValue;
        }
        return isBlankValue(configuredValue) ? "" : configuredValue.trim();
    }

    private static String readDotenvSetting(String key) {
        return readDotenvSetting(key, Path.of(System.getProperty("user.dir")));
    }

    static String readDotenvSetting(String key, Path workingDirectory) {
        for (Path location : configLocations(workingDirectory)) {
            if (!Files.isRegularFile(location)) {
                continue;
            }
            try {
                for (String line : Files.readAllLines(location)) {
                    String value = parseSettingLine(line, key);
                    if (value != null) {
                        return value;
                    }
                }
            } catch (IOException exception) {
                LOGGER.warn("Could not read optional OpenRouter configuration file {}.", location, exception);
            }
        }
        return "";
    }

    static String parseSettingLine(String line, String key) {
        String normalizedLine = line.stripLeading();
        if (!normalizedLine.isEmpty() && normalizedLine.charAt(0) == '\uFEFF') {
            normalizedLine = normalizedLine.substring(1);
        }
        String prefix = key + "=";
        if (!normalizedLine.startsWith(prefix)) {
            return null;
        }
        String value = normalizedLine.substring(prefix.length()).trim();
        if ((value.startsWith("\"") && value.endsWith("\""))
                || (value.startsWith("'") && value.endsWith("'"))) {
            value = value.substring(1, value.length() - 1);
        }
        return value;
    }

    private static Path[] configLocations(Path workingDirectory) {
        Path normalizedWorkingDirectory = workingDirectory.toAbsolutePath().normalize();
        return new Path[] {
                normalizedWorkingDirectory.resolve("backend").resolve(".env"),
                normalizedWorkingDirectory.resolve(".env"),
                normalizedWorkingDirectory.resolve("..").resolve("backend").resolve(".env").normalize(),
                normalizedWorkingDirectory.resolve("..").resolve(".env").normalize()
        };
    }

    private static boolean isBlankValue(String value) {
        return value == null || value.isBlank();
    }

    private String httpFailureMessage(int statusCode) {
        if (statusCode == 401 || statusCode == 403) {
            return "OpenRouter authentication failed.";
        }
        if (statusCode == 429) {
            return "OpenRouter rate limit or quota was exceeded.";
        }
        if (statusCode == 404) {
            return "OpenRouter has no available provider for the configured model '"
                    + sanitizeDiagnostic(model, apiKey, 120) + "'. Update OPENROUTER_MODEL.";
        }
        if (statusCode == 400) {
            return "OpenRouter rejected the request; check that OPENROUTER_MODEL is a valid model ID.";
        }
        if (statusCode >= 500) {
            return "OpenRouter provider is unavailable.";
        }
        return "OpenRouter request failed with HTTP status " + statusCode + ".";
    }

    private String safePatchDiagnostic(String message) {
        if (message == null || message.isBlank()) {
            return "validation failed.";
        }
        String sanitized = message.replaceAll("\\p{Cntrl}", " ").trim();
        return sanitized.length() <= 160 ? sanitized : sanitized.substring(0, 160) + "...";
    }

    private void logProviderFailure(RestClientResponseException exception) {
        ProviderError providerError = providerError(exception.getResponseBodyAsString(), apiKey);
        LOGGER.warn("OpenRouter request failed: status={}, providerCode={}, providerMessage={}",
                exception.getStatusCode().value(), providerError.code(), providerError.message());
    }

    static ProviderError providerError(String responseBody, String secret) {
        String code = "unknown";
        String message = "Provider returned no diagnostic message.";
        try {
            JsonNode error = OBJECT_MAPPER.readTree(responseBody).path("error");
            if (error.isObject()) {
                if (error.path("code").isValueNode() && !error.path("code").asText().isBlank()) {
                    code = error.path("code").asText();
                }
                if (error.path("message").isTextual() && !error.path("message").asText().isBlank()) {
                    message = error.path("message").asText();
                }
            }
        } catch (Exception ignored) {
            // Keep diagnostics bounded and generic when the provider response is not JSON.
        }
        return new ProviderError(sanitizeDiagnostic(code, secret, 80),
                sanitizeDiagnostic(message, secret, 300));
    }

    private static String sanitizeDiagnostic(String value, String secret, int maxLength) {
        String sanitized = value == null ? "" : value.replaceAll("\\p{Cntrl}", " ").trim();
        if (secret != null && !secret.isBlank()) {
            sanitized = sanitized.replace(secret, "[redacted]");
        }
        return sanitized.length() <= maxLength ? sanitized : sanitized.substring(0, maxLength) + "...";
    }

    private static RestClient defaultClient(RestClient.Builder clientBuilder, Duration requestTimeout) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(15));
        // Bounds the wait for response headers; the body is bounded by the deadline watchdog in send().
        factory.setReadTimeout(requestTimeout);
        return clientBuilder.requestFactory(factory).build();
    }

    public static class LLMConfigurationException extends RuntimeException {
        public LLMConfigurationException(String message) {
            super(message);
        }
    }

    public static class LLMServiceException extends RuntimeException {
        public LLMServiceException(String message, Throwable cause) {
            super(message, cause);
        }

        public LLMServiceException(String message) {
            super(message);
        }
    }

    /** The provider answered, but not with a usable patch proposal; another attempt may succeed. */
    public static class InvalidProposalException extends LLMServiceException {
        public InvalidProposalException(String message, Throwable cause) {
            super(message, cause);
        }

        public InvalidProposalException(String message) {
            super(message);
        }
    }

    record ProviderError(String code, String message) {
    }

    private record ProviderReply(String content, String servedModel, String diagnostics) {
    }

    public record ConfigurationStatus(boolean apiKeyConfigured, boolean modelConfigured, String selectedModel) {
        public boolean ready() {
            return apiKeyConfigured && modelConfigured;
        }
    }
}
