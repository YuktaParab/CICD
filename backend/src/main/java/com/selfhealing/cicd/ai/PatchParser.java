package com.selfhealing.cicd.ai;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.io.JsonEOFException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfhealing.cicd.rca.RepairStrategy;
import com.selfhealing.cicd.repair.PatchProposal;

public final class PatchParser {

    // Duplicate keys are rejected so a second value can never override the first.
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final int MAX_REPLACEMENT_CHARS = 200_000;

    public PatchProposal parse(String json) {
        if (json == null || json.isBlank()) {
            throw new PatchValidationException("LLM response is empty.");
        }
        String normalized = normalizeJson(json);
        if (!normalized.startsWith("{")) {
            throw new PatchValidationException("LLM response is not a JSON object; it starts with: \""
                    + preview(normalized) + "\"");
        }
        try (JsonParser jsonParser = OBJECT_MAPPER.createParser(normalized)) {
            JsonNode root = OBJECT_MAPPER.readTree(jsonParser);
            if (hasTrailingContent(jsonParser)) {
                throw new PatchValidationException("LLM response has unexpected content after the JSON object.");
            }
            if (root == null || !root.isObject()) {
                throw new PatchValidationException("LLM response must be a JSON object.");
            }

            boolean success = requiredBoolean(root, "success");
            RepairStrategy strategy = parseStrategy(root);
            String summary = requiredText(root, "summary");
            String filePath = requiredText(root, "filePath");
            String replacementContent = requiredText(root, "replacementContent");
            String explanation = requiredText(root, "explanation");
            validateFilePath(filePath);
            validateReplacementContent(replacementContent);
            return new PatchProposal(success, strategy, summary, filePath, replacementContent, explanation);
        } catch (PatchValidationException exception) {
            throw exception;
        } catch (JsonEOFException exception) {
            throw new PatchValidationException("LLM response JSON is truncated.", exception);
        } catch (JsonProcessingException exception) {
            String message = exception.getOriginalMessage() == null ? "" : exception.getOriginalMessage();
            if (message.startsWith("Duplicate field")) {
                throw new PatchValidationException("LLM response contains a duplicate field.", exception);
            }
            throw new PatchValidationException("LLM response was not valid JSON: " + preview(message), exception);
        } catch (IOException exception) {
            throw new PatchValidationException("LLM response could not be read.", exception);
        }
    }

    private boolean hasTrailingContent(JsonParser jsonParser) {
        try {
            return jsonParser.nextToken() != null;
        } catch (IOException exception) {
            return true;
        }
    }

    private void validateReplacementContent(String replacementContent) {
        if (replacementContent.length() > MAX_REPLACEMENT_CHARS) {
            throw new PatchValidationException("Replacement content is too large.");
        }
        if (replacementContent.indexOf('\0') >= 0) {
            throw new PatchValidationException("Replacement content must be text.");
        }
    }

    private static String preview(String value) {
        String sanitized = value.replaceAll("\\p{Cntrl}", " ").strip();
        return sanitized.length() <= 60 ? sanitized : sanitized.substring(0, 60) + "...";
    }

    private String normalizeJson(String response) {
        String normalized = response.strip();
        if (normalized.startsWith("\uFEFF")) {
            normalized = normalized.substring(1).stripLeading();
        }
        if (!normalized.startsWith("```") || !normalized.endsWith("```")) {
            return normalized;
        }
        int firstLineEnd = normalized.indexOf('\n');
        if (firstLineEnd < 0) {
            throw new PatchValidationException("LLM response code fence is empty.");
        }
        String language = normalized.substring(3, firstLineEnd).trim();
        if (!language.isEmpty() && !"json".equalsIgnoreCase(language)) {
            throw new PatchValidationException("LLM response must use a JSON code fence.");
        }
        return normalized.substring(firstLineEnd + 1, normalized.length() - 3).strip();
    }

    public static void validateFilePath(String filePath) {
        if (filePath == null || filePath.isBlank()) {
            throw new PatchValidationException("Patch file path is required.");
        }
        String normalizedSeparators = filePath.replace('\\', '/');
        if (normalizedSeparators.startsWith("/") || normalizedSeparators.matches("^[A-Za-z]:/.*")
                || normalizedSeparators.startsWith("//")) {
            throw new PatchValidationException("Absolute patch paths are not allowed.");
        }
        Path path;
        try {
            path = Paths.get(filePath);
        } catch (RuntimeException exception) {
            throw new PatchValidationException("Patch file path is invalid.", exception);
        }
        for (Path segment : path) {
            if ("..".equals(segment.toString())) {
                throw new PatchValidationException("Path traversal is not allowed.");
            }
            String value = segment.toString();
            if (".git".equalsIgnoreCase(value) || ".env".equalsIgnoreCase(value)
                    || value.toLowerCase().startsWith(".env.")) {
                throw new PatchValidationException("Protected files are not allowed.");
            }
            String lower = value.toLowerCase();
            if (lower.endsWith(".pem") || lower.endsWith(".key") || "id_rsa".equalsIgnoreCase(value)) {
                throw new PatchValidationException("Private key files are not allowed.");
            }
        }
    }

    private RepairStrategy parseStrategy(JsonNode root) {
        String value = requiredText(root, "strategy");
        try {
            return RepairStrategy.valueOf(value);
        } catch (IllegalArgumentException exception) {
            throw new PatchValidationException("Unknown repair strategy.", exception);
        }
    }

    private String requiredText(JsonNode root, String field) {
        JsonNode value = requiredValue(root, field);
        if (!value.isTextual()) {
            throw new PatchValidationException("Invalid field " + field + ": expected a string but was "
                    + typeName(value) + ".");
        }
        if (value.asText().isBlank()) {
            throw new PatchValidationException("Invalid field " + field + ": must not be empty.");
        }
        return value.asText();
    }

    private boolean requiredBoolean(JsonNode root, String field) {
        JsonNode value = requiredValue(root, field);
        if (!value.isBoolean()) {
            throw new PatchValidationException("Invalid field " + field + ": expected a boolean but was "
                    + typeName(value) + ".");
        }
        return value.asBoolean();
    }

    private JsonNode requiredValue(JsonNode root, String field) {
        JsonNode value = root.get(field);
        if (value == null) {
            throw new PatchValidationException("Missing field: " + field + ".");
        }
        return value;
    }

    private String typeName(JsonNode value) {
        return value.isNull() ? "null" : value.getNodeType().name().toLowerCase();
    }

    public static class PatchValidationException extends RuntimeException {
        public PatchValidationException(String message) {
            super(message);
        }

        public PatchValidationException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
