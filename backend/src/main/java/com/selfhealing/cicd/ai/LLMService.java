package com.selfhealing.cicd.ai;

import java.time.Duration;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

    private final RestClient client;
    private final String apiKey;
    private final String model;
    private final PatchParser patchParser;

    @Autowired
    public LLMService(
            RestClient.Builder clientBuilder,
            @Value("${OPENROUTER_API_KEY:}") String apiKey,
            @Value("${OPENROUTER_MODEL:}") String model) {
        this(defaultClient(clientBuilder), resolveSetting(apiKey, "OPENROUTER_API_KEY"),
                resolveSetting(model, "OPENROUTER_MODEL"), new PatchParser());
    }

    public LLMService(RestClient client, String apiKey, String model, PatchParser patchParser) {
        this.client = client;
        this.apiKey = apiKey;
        this.model = model;
        this.patchParser = patchParser;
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
        try {
            Map<String, Object> request = Map.of(
                    "model", model,
                    "messages", new Object[] {
                            Map.of("role", "system", "content",
                                    "Return only a structured JSON patch proposal."),
                            Map.of("role", "user", "content", prompt)
                    });
            String response = client.post()
                    .uri(OPENROUTER_URL)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .header("Authorization", "Bearer " + apiKey)
                    .body(request)
                    .retrieve()
                    .body(String.class);
            return patchParser.parse(extractContent(response));
        } catch (RestClientResponseException exception) {
            logProviderFailure(exception);
            throw new LLMServiceException(httpFailureMessage(exception.getStatusCode().value()), exception);
        } catch (ResourceAccessException exception) {
            throw new LLMServiceException("OpenRouter request timed out or was unreachable.", exception);
        } catch (LLMServiceException exception) {
            throw exception;
        } catch (PatchParser.PatchValidationException exception) {
            throw new LLMServiceException("OpenRouter returned an invalid patch proposal: "
                    + safePatchDiagnostic(exception.getMessage()), exception);
        } catch (RuntimeException exception) {
            throw new LLMServiceException("OpenRouter response could not be processed.", exception);
        }
    }

    public ConfigurationStatus configurationStatus() {
        return new ConfigurationStatus(!isBlank(apiKey), !isBlank(model));
    }

    private String extractContent(String response) {
        if (isBlank(response)) {
            throw new LLMServiceException("OpenRouter returned an empty response.");
        }
        try {
            JsonNode root = OBJECT_MAPPER.readTree(response);
            JsonNode choices = root.path("choices");
            JsonNode content = choices.isArray() && !choices.isEmpty()
                    ? choices.get(0).path("message").path("content")
                    : null;
            if (content == null || !content.isTextual() || content.asText().isBlank()) {
                throw new LLMServiceException("OpenRouter response did not contain proposal content.");
            }
            return content.asText();
        } catch (LLMServiceException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new LLMServiceException("OpenRouter returned malformed JSON.", exception);
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String resolveSetting(String configuredValue, String key) {
        if (!isBlankValue(configuredValue)) {
            return configuredValue;
        }
        String environmentValue = System.getenv(key);
        if (!isBlankValue(environmentValue)) {
            return environmentValue;
        }
        for (Path location : configLocations()) {
            try {
                for (String line : Files.readAllLines(location)) {
                    String value = parseSettingLine(line, key);
                    if (value != null) {
                        return value;
                    }
                }
            } catch (IOException ignored) {
                // Optional local configuration is handled as not configured.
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

    private static Path[] configLocations() {
        Path workingDirectory = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        return new Path[] {
                workingDirectory.resolve(".env"),
                workingDirectory.resolve("backend").resolve(".env"),
                workingDirectory.resolve("..").resolve(".env").normalize(),
                workingDirectory.resolve("..").resolve("backend").resolve(".env").normalize()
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

    private static RestClient defaultClient(RestClient.Builder clientBuilder) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(15));
        factory.setReadTimeout(Duration.ofSeconds(30));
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

    record ProviderError(String code, String message) {
    }

    public record ConfigurationStatus(boolean apiKeyConfigured, boolean modelConfigured) {
        public boolean ready() {
            return apiKeyConfigured && modelConfigured;
        }
    }
}
