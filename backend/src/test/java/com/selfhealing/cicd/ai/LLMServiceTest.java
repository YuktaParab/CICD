package com.selfhealing.cicd.ai;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.test.web.client.MockRestServiceServer;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class LLMServiceTest {

    @TempDir
    private Path tempDirectory;

    private RestClient.Builder clientBuilder;

    @BeforeEach
    void setUp() {
        clientBuilder = RestClient.builder();
    }

    @Test
    void parsesSuccessfulStructuredProviderResponse() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andExpect(header("Authorization", "Bearer test-key"))
                .andExpect(jsonPath("$.model").value("recursive/flint-v1.1:free"))
                .andExpect(jsonPath("$.max_completion_tokens").value(16384))
                .andExpect(jsonPath("$.response_format.type").value("json_schema"))
                .andExpect(jsonPath("$.response_format.json_schema.strict").value(true))
                .andExpect(jsonPath("$.response_format.json_schema.schema.required.length()").value(6))
                .andExpect(jsonPath("$.provider.require_parameters").value(true))
                .andRespond(withSuccess(providerBody("recursive/flint-v1.1:free", "stop", VALID_PATCH, 44, 32),
                        MediaType.APPLICATION_JSON));

        LLMService service = new LLMService(clientBuilder.build(), "test-key", "recursive/flint-v1.1:free",
                new PatchParser());

        var proposal = service.propose("repair prompt");

        assertTrue(proposal.success());
        assertEquals("src/app.js", proposal.filePath());
        server.verify();
    }

    @Test
    void reportsModelNotFoundHttp404WithoutExposingProviderBody() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andExpect(jsonPath("$.model").value("missing-model"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":{\"code\":\"model_not_found\",\"message\":\"model unavailable\"}}"));

        LLMService service = new LLMService(clientBuilder.build(), "test-key", "missing-model", new PatchParser());

        LLMService.LLMServiceException exception =
                assertThrows(LLMService.LLMServiceException.class, () -> service.propose("repair prompt"));

        assertEquals("OpenRouter has no available provider for the configured model 'missing-model'. "
                + "Update OPENROUTER_MODEL.", exception.getMessage());
        assertFalse(exception.getMessage().contains("test-key"));
        server.verify();
    }

    @Test
    void reportsInvalidModelHttp400() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":{\"code\":400,\"message\":\"not a valid model ID\"}}"));

        LLMService service = new LLMService(clientBuilder.build(), "test-key", "bad model", new PatchParser());

        LLMService.LLMServiceException exception =
                assertThrows(LLMService.LLMServiceException.class, () -> service.propose("repair prompt"));

        assertEquals("OpenRouter rejected the request; check that OPENROUTER_MODEL is a valid model ID.",
                exception.getMessage());
        server.verify();
    }

    @Test
    void endlessKeepAliveResponseIsCutOffAtTheDeadlineInsteadOfHanging() {
        // Reproduces the "Running repair..." hang: OpenRouter answers 200 and then streams whitespace while a
        // slow free model works, so per-read socket timeouts never fire.
        KeepAliveBody body = new KeepAliveBody();
        org.springframework.mock.http.client.MockClientHttpResponse response =
                new org.springframework.mock.http.client.MockClientHttpResponse(body, HttpStatus.OK);
        RestClient client = RestClient.builder().requestFactory((uri, method) -> {
            org.springframework.mock.http.client.MockClientHttpRequest request =
                    new org.springframework.mock.http.client.MockClientHttpRequest(method, uri);
            request.setResponse(response);
            return request;
        }).build();
        LLMService service = new LLMService(client, "test-key", "slow/model", new PatchParser(),
                java.time.Duration.ofMillis(300));

        LLMService.LLMServiceException exception = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                java.time.Duration.ofSeconds(10),
                () -> assertThrows(LLMService.LLMServiceException.class, () -> service.propose("repair prompt")));

        assertTrue(exception.getMessage().startsWith("OpenRouter did not return a complete response within"),
                exception.getMessage());
        assertFalse(exception instanceof LLMService.InvalidProposalException, "a timeout must not be retried");
        assertTrue(body.closed, "the deadline must close the provider connection");
    }

    @Test
    void reportsUnreachableProviderAsFailure() {
        RestClient client = RestClient.builder().requestFactory((uri, method) -> {
            throw new java.net.ConnectException("Connection refused");
        }).build();
        LLMService service = new LLMService(client, "test-key", "test-model", new PatchParser());

        LLMService.LLMServiceException exception =
                assertThrows(LLMService.LLMServiceException.class, () -> service.propose("repair prompt"));

        assertEquals("OpenRouter request timed out or was unreachable.", exception.getMessage());
    }

    /** Emits one space every 20 ms until closed, like a keep-alive stream from a slow provider. */
    private static final class KeepAliveBody extends java.io.InputStream {
        private volatile boolean closed;

        @Override
        public int read() throws java.io.IOException {
            byte[] single = new byte[1];
            return read(single, 0, 1) < 0 ? -1 : single[0];
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws java.io.IOException {
            if (closed) {
                throw new java.io.IOException("Stream closed");
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException(exception);
            }
            if (closed) {
                throw new java.io.IOException("Stream closed");
            }
            buffer[offset] = ' ';
            return 1;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    @Test
    void fallsBackToPlainRequestWhenStructuredOutputIsUnsupported() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andExpect(jsonPath("$.response_format").exists())
                .andRespond(withStatus(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":{\"code\":404,\"message\":\"No endpoints found that can handle the requested parameters.\"}}"));
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andExpect(jsonPath("$.response_format").doesNotExist())
                .andExpect(jsonPath("$.provider").doesNotExist())
                .andRespond(withSuccess(providerBody("plain/model", "stop", VALID_PATCH), MediaType.APPLICATION_JSON));

        var proposal = new LLMService(clientBuilder.build(), "test-key", "plain/model", new PatchParser())
                .propose("repair prompt");

        assertEquals("src/app.js", proposal.filePath());
        server.verify();
    }

    @Test
    void doesNotFallBackForServerErrors() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        LLMService service = new LLMService(clientBuilder.build(), "test-key", "test-model", new PatchParser());

        LLMService.LLMServiceException exception =
                assertThrows(LLMService.LLMServiceException.class, () -> service.propose("repair prompt"));
        assertEquals("OpenRouter rate limit or quota was exceeded.", exception.getMessage());
        server.verify();
    }

    @Test
    void namesServedModelWhenRouterReturnsNonPatchText() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andRespond(withSuccess(providerBody("nvidia/nemotron-3.5-content-safety:free", "stop",
                        "User Safety: safe"), MediaType.APPLICATION_JSON));

        LLMService service = new LLMService(clientBuilder.build(), "test-key", "openrouter/free", new PatchParser());

        LLMService.LLMServiceException exception =
                assertThrows(LLMService.LLMServiceException.class, () -> service.propose("repair prompt"));
        assertTrue(exception.getMessage().contains(
                "OpenRouter returned an invalid patch proposal from nvidia/nemotron-3.5-content-safety:free"));
        assertTrue(exception.getMessage().contains(
                "LLM response is not a JSON object; it starts with: \"User Safety: safe\""));
    }

    @Test
    void reportsTruncatedProviderResponse() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andRespond(withSuccess(providerBody("some/model", "length",
                        VALID_PATCH.substring(0, 60), 734, 16_384), MediaType.APPLICATION_JSON));

        LLMService service = new LLMService(clientBuilder.build(), "test-key", "test-model", new PatchParser());

        LLMService.LLMServiceException exception =
                assertThrows(LLMService.LLMServiceException.class, () -> service.propose("repair prompt"));
        assertTrue(exception.getMessage().contains(
                "OpenRouter response from some/model was truncated before the patch was complete"));
        assertTrue(exception.getMessage().contains("finish_reason=length"));
        assertTrue(exception.getMessage().contains("prompt_tokens=734"));
        assertTrue(exception.getMessage().contains("completion_tokens=16384"));
        assertTrue(exception.getMessage().contains("prompt_chars=13"));
        assertTrue(exception.getMessage().contains("response_chars=60"));
        assertTrue(exception.getMessage().contains("no patch was applied"));
    }

    @Test
    void rejectsResponsesThatDidNotFinishNormallyEvenIfContentLooksValid() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andRespond(withSuccess(providerBody("some/model", "content_filter", VALID_PATCH),
                        MediaType.APPLICATION_JSON));

        LLMService service = new LLMService(clientBuilder.build(), "test-key", "test-model", new PatchParser());

        LLMService.InvalidProposalException exception =
                assertThrows(LLMService.InvalidProposalException.class, () -> service.propose("repair prompt"));

        assertTrue(exception.getMessage().contains("finish_reason=content_filter"));
        assertTrue(exception.getMessage().contains("completion_tokens="));
        server.verify();
    }

    @Test
    void distinguishesMalformedPatchJsonFromTokenLimitTruncation() {
        LLMService.LLMServiceException exception = assertThrows(LLMService.LLMServiceException.class,
                () -> serviceReturningContent("{\"success\":true,\"strategy\":\"FIX_TEST\",\"summary\":\"unfinished")
                        .propose("repair prompt"));

        assertTrue(exception.getMessage().contains("finish_reason=unreported"));
        assertTrue(exception.getMessage().contains("LLM response JSON is truncated."));
        assertFalse(exception.getMessage().contains("max_completion_tokens="));
    }

    @Test
    void distinguishesAnInterruptedProviderEnvelope() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andRespond(withSuccess("{\"choices\":[", MediaType.APPLICATION_JSON));

        LLMService service = new LLMService(clientBuilder.build(), "test-key", "test-model", new PatchParser());

        LLMService.InvalidProposalException exception =
                assertThrows(LLMService.InvalidProposalException.class, () -> service.propose("repair prompt"));

        assertTrue(exception.getMessage().startsWith("OpenRouter response envelope ended before completion"));
        assertTrue(exception.getMessage().contains("response_body_chars="));
        server.verify();
    }

    @Test
    void reportsModelRefusal() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andRespond(withSuccess("{\"model\":\"some/model\",\"choices\":[{\"finish_reason\":\"stop\","
                        + "\"message\":{\"content\":null,\"refusal\":\"I can't help with that.\"}}]}",
                        MediaType.APPLICATION_JSON));

        LLMService service = new LLMService(clientBuilder.build(), "test-key", "test-model", new PatchParser());

        LLMService.LLMServiceException exception =
                assertThrows(LLMService.LLMServiceException.class, () -> service.propose("repair prompt"));
        assertTrue(exception.getMessage().startsWith("OpenRouter model some/model refused to propose a patch"));
    }

    @Test
    void rejectsEmptyProposalContent() {
        LLMService.LLMServiceException exception = assertThrows(LLMService.LLMServiceException.class,
                () -> serviceReturningContent("   ").propose("repair prompt"));

        assertTrue(exception.getMessage().startsWith("OpenRouter response did not contain proposal content"));
    }

    @Test
    void rejectsProseInsteadOfStructuredPatch() {
        LLMService.LLMServiceException exception = assertThrows(LLMService.LLMServiceException.class,
                () -> serviceReturningContent("Sure! Change line 3 to fix it.").propose("repair prompt"));

        assertTrue(exception.getMessage().startsWith("OpenRouter returned an invalid patch proposal"));
    }

    @Test
    void rejectsPatchMissingReplacementContent() {
        String content = "{\"success\":true,\"strategy\":\"FIX_TEST\",\"summary\":\"s\","
                + "\"filePath\":\"src/app.js\",\"replacementContent\":\"\",\"explanation\":\"e\"}";

        LLMService.LLMServiceException exception = assertThrows(LLMService.LLMServiceException.class,
                () -> serviceReturningContent(content).propose("repair prompt"));

        assertTrue(exception.getMessage().contains("replacementContent"));
    }

    @Test
    void acceptsJsonCodeFencedPatch() {
        String content = "```json\n{\"success\":true,\"strategy\":\"FIX_TEST\",\"summary\":\"s\","
                + "\"filePath\":\"src/app.js\",\"replacementContent\":\"fixed\",\"explanation\":\"e\"}\n```";

        var proposal = serviceReturningContent(content).propose("repair prompt");

        assertEquals("src/app.js", proposal.filePath());
        assertEquals("fixed", proposal.replacementContent());
    }

    @Test
    void rejectsMalformedProviderResponse() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andRespond(withSuccess("{\"choices\":[]}", MediaType.APPLICATION_JSON));

        LLMService service = new LLMService(clientBuilder.build(), "test-key", "test-model", new PatchParser());

        LLMService.LLMServiceException exception =
                assertThrows(LLMService.LLMServiceException.class, () -> service.propose("repair prompt"));

        assertTrue(exception.getMessage().startsWith("OpenRouter response did not contain proposal content"));
        server.verify();
    }

    @Test
    void reportsProviderFailureWithoutTreatingItAsARepair() {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":{\"code\":\"temporarily_unavailable\",\"message\":\"try later\"}}"));

        LLMService service = new LLMService(clientBuilder.build(), "test-key", "test-model", new PatchParser());

        LLMService.LLMServiceException exception =
                assertThrows(LLMService.LLMServiceException.class, () -> service.propose("repair prompt"));

        assertEquals("OpenRouter provider is unavailable.", exception.getMessage());
        server.verify();
    }

    @Test
    void rejectsMissingApiKeyBeforeMakingRequest() {
        LLMService service = new LLMService(RestClient.builder().build(), "", "test-model", new PatchParser());

        assertThrows(LLMService.LLMConfigurationException.class, () -> service.propose("prompt"));
    }

    @Test
    void rejectsMissingModelBeforeMakingRequest() {
        LLMService service = new LLMService(RestClient.builder().build(), "not-used", "", new PatchParser());

        assertThrows(LLMService.LLMConfigurationException.class, () -> service.propose("prompt"));
    }

    @Test
    void rejectsMissingPromptBeforeMakingRequest() {
        LLMService service = new LLMService(RestClient.builder().build(), "not-used", "test-model", new PatchParser());

        assertThrows(LLMService.LLMConfigurationException.class, () -> service.propose(""));
    }

    @Test
    void readsFirstDotenvSettingWhenFileHasUtf8Bom() {
        assertEquals("value", LLMService.parseSettingLine("\uFEFFOPENROUTER_API_KEY=value",
                "OPENROUTER_API_KEY"));
    }

    @Test
    void prefersEnvironmentAndDotenvValuesOverStaleSpringProperties() {
        assertEquals("environment-model",
                LLMService.selectSetting("stale-property", "environment-model", "dotenv-model"));
        assertEquals("dotenv-model", LLMService.selectSetting("stale-property", "", "dotenv-model"));
        assertEquals("spring-model", LLMService.selectSetting("spring-model", "", ""));
    }

    @Test
    void loadsOpenRouterModelFromBackendDotenvFromRepositoryOrBackendWorkingDirectory() throws Exception {
        Path backendDirectory = tempDirectory.resolve("backend");
        Files.createDirectories(backendDirectory);
        Files.writeString(backendDirectory.resolve(".env"),
                "OPENROUTER_MODEL=openai/test-model\nSELF_HEALING_LLM_TIMEOUT_SECONDS=90\n");

        assertEquals("openai/test-model",
                LLMService.readDotenvSetting("OPENROUTER_MODEL", tempDirectory));
        assertEquals("openai/test-model",
                LLMService.readDotenvSetting("OPENROUTER_MODEL", backendDirectory));
    }

    @Test
    void sanitizesStructuredProviderDiagnosticsWithoutExposingSecretOrRawBody() {
        String secret = "secret-token";
        LLMService.ProviderError error = LLMService.providerError(
                "{\"error\":{\"code\":\"model_not_found\",\"message\":\"bad "
                        + secret + "\\nraw-details\"}}", secret);

        assertEquals("model_not_found", error.code());
        assertTrue(error.message().contains("[redacted]"));
        assertFalse(error.message().contains(secret));
        assertFalse(error.message().contains("\n"));
        assertFalse(error.message().contains("{\"error\""));
    }

    private static final String VALID_PATCH = "{\"success\":true,\"strategy\":\"FIX_TEST\",\"summary\":\"s\","
            + "\"filePath\":\"src/app.js\",\"replacementContent\":\"fixed\",\"explanation\":\"e\"}";

    private static String providerBody(String servedModel, String finishReason, String content) {
        return providerBody(servedModel, finishReason, content, 128, Math.max(1, content.length() / 4));
    }

    private static String providerBody(String servedModel, String finishReason, String content,
            int promptTokens, int completionTokens) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of(
                    "model", servedModel,
                    "choices", java.util.List.of(java.util.Map.of("finish_reason", finishReason,
                            "message", java.util.Map.of("content", content))),
                    "usage", java.util.Map.of("prompt_tokens", promptTokens,
                            "completion_tokens", completionTokens)));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private LLMService serviceReturningContent(String content) {
        MockRestServiceServer server = MockRestServiceServer.bindTo(clientBuilder).build();
        String body;
        try {
            body = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(
                    java.util.Map.of("choices", java.util.List.of(
                            java.util.Map.of("message", java.util.Map.of("content", content)))));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
        server.expect(requestTo("https://openrouter.ai/api/v1/chat/completions"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        return new LLMService(clientBuilder.build(), "test-key", "test-model", new PatchParser());
    }
}
