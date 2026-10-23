package com.selfhealing.cicd.ai;

import java.nio.file.Path;
import java.nio.file.Paths;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfhealing.cicd.rca.RepairStrategy;
import com.selfhealing.cicd.repair.PatchProposal;

public final class PatchParser {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public PatchProposal parse(String json) {
        if (json == null || json.isBlank()) {
            throw new PatchValidationException("LLM response is empty.");
        }
        try {
            JsonNode root = OBJECT_MAPPER.readTree(normalizeJson(json));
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
            return new PatchProposal(success, strategy, summary, filePath, replacementContent, explanation);
        } catch (PatchValidationException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new PatchValidationException("LLM response was not valid JSON.", exception);
        }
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
        JsonNode value = root.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new PatchValidationException("Missing or invalid field: " + field);
        }
        return value.asText();
    }

    private boolean requiredBoolean(JsonNode root, String field) {
        JsonNode value = root.get(field);
        if (value == null || !value.isBoolean()) {
            throw new PatchValidationException("Missing or invalid field: " + field);
        }
        return value.asBoolean();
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
