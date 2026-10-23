package com.selfhealing.cicd.orchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;

import com.selfhealing.cicd.ai.LLMService;
import com.selfhealing.cicd.ai.RepairPromptBuilder;
import com.selfhealing.cicd.docker.DockerExecutionResult;
import com.selfhealing.cicd.docker.DockerExecutionService;
import com.selfhealing.cicd.parser.LogParser;
import com.selfhealing.cicd.rca.RepairStrategy;
import com.selfhealing.cicd.rca.RootCauseEngine;
import com.selfhealing.cicd.repair.PatchApplier;
import com.selfhealing.cicd.repair.PatchProposal;
import com.selfhealing.cicd.repair.RepairPlanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SelfHealingOrchestrationServiceTest {

    @TempDir
    Path workingDirectory;

    @Test
    void succeedsAfterApplyingPatchAndVerifying() throws Exception {
        SelfHealingFixtures fixtures = fixtures(1);
        when(fixtures.llm.propose(any())).thenReturn(fixtures.proposal);
        when(fixtures.docker.verify(any())).thenReturn(success());

        SelfHealingResult result = fixtures.service.heal(request());

        assertEquals(SelfHealingResult.Status.SUCCESS, result.status());
        assertEquals(1, result.attempts().size());
        org.junit.jupiter.api.Assertions.assertNotNull(result.publicationId());
        assertEquals("fixed", Files.readString(workingDirectory.resolve("src/app.js")));
        verify(fixtures.docker).verify(any());
    }

    @Test
    void stopsWhenRepairGenerationFails() {
        SelfHealingFixtures fixtures = fixtures(2);
        when(fixtures.llm.propose(any())).thenThrow(new LLMService.LLMServiceException("llm failed"));

        SelfHealingResult result = fixtures.service.heal(request());

        assertEquals(SelfHealingResult.Status.REPAIR_FAILED, result.status());
        verify(fixtures.docker, never()).verify(any());
    }

    @Test
    void exhaustsConfiguredRetriesAfterVerificationFailures() {
        SelfHealingFixtures fixtures = fixtures(2);
        when(fixtures.llm.propose(any())).thenReturn(fixtures.proposal,
                new PatchProposal(true, RepairStrategy.FIX_TEST, "second", "src/app.js", "second", "second"));
        when(fixtures.docker.verify(any())).thenReturn(failure("first"), failure("second"));

        SelfHealingResult result = fixtures.service.heal(request());

        assertEquals(SelfHealingResult.Status.RETRY_EXHAUSTED, result.status());
        assertEquals(2, result.attempts().size());
    }

    @Test
    void stopsWithoutCallingRepairForUnknownFailure() {
        SelfHealingFixtures fixtures = fixtures(2);
        SelfHealingResult result = fixtures.service.heal(new SelfHealingRequest("informational output",
                "test/repository", workingDirectory));

        assertEquals(SelfHealingResult.Status.NON_REPAIRABLE, result.status());
        verify(fixtures.llm, never()).propose(any());
    }

    private SelfHealingRequest request() {
        return new SelfHealingRequest("npm test\nFAIL src/app.js", "test/repository", workingDirectory);
    }

    private SelfHealingFixtures fixtures(int maxAttempts) {
        RepairPlanner planner = new RepairPlanner();
        RepairPromptBuilder promptBuilder = new RepairPromptBuilder();
        LLMService llm = org.mockito.Mockito.mock(LLMService.class);
        DockerExecutionService docker = org.mockito.Mockito.mock(DockerExecutionService.class);
        PatchProposal proposal = new PatchProposal(true, RepairStrategy.FIX_TEST, "fix", "src/app.js",
                "fixed", "fix explanation");
        SelfHealingOrchestrationService service = new SelfHealingOrchestrationService(new LogParser(),
                new RootCauseEngine(), planner, promptBuilder, llm, docker, new PatchApplier(), maxAttempts);
        return new SelfHealingFixtures(service, llm, docker, proposal);
    }

    private DockerExecutionResult success() {
        return new DockerExecutionResult(true, 0, true, true, true, "ok", "", null, 1, null);
    }

    private DockerExecutionResult failure(String reason) {
        return new DockerExecutionResult(false, 1, false, false, true,
                "npm test\nFAIL src/app.js", reason, "TEST", 1, reason);
    }

    private record SelfHealingFixtures(SelfHealingOrchestrationService service, LLMService llm,
            DockerExecutionService docker, PatchProposal proposal) {
    }
}
