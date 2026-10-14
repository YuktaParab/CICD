package com.selfhealing.cicd.ai;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class LLMServiceTest {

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
}
