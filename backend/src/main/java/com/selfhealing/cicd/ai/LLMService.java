package com.selfhealing.cicd.ai;

import java.time.Duration;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfhealing.cicd.repair.PatchProposal;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

@Service
public class LLMService {

    private static final String OPENROUTER_URL = "https://openrouter.ai/api/v1/chat/completions";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final RestClient client;
    private final String apiKey;
    private final String model;
    private final PatchParser patchParser;

    public LLMService() {
        this(defaultClient(), System.getenv("OPENROUTER_API_KEY"),
                System.getenv("OPENROUTER_MODEL"), new PatchParser());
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
            throw new LLMServiceException("OpenRouter request failed.", exception);
        } catch (ResourceAccessException exception) {
            throw new LLMServiceException("OpenRouter request timed out or was unreachable.", exception);
        } catch (PatchParser.PatchValidationException exception) {
            throw new LLMServiceException("OpenRouter returned an invalid patch proposal.", exception);
        } catch (RuntimeException exception) {
            throw new LLMServiceException("OpenRouter response could not be processed.", exception);
        }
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

    private static RestClient defaultClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(15));
        factory.setReadTimeout(Duration.ofSeconds(30));
        return RestClient.builder().requestFactory(factory).build();
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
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
}
