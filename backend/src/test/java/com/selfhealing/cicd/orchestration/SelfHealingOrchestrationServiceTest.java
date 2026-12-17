package com.selfhealing.cicd.orchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.selfhealing.cicd.ai.LLMService;
import com.selfhealing.cicd.ai.RepairPromptBuilder;
import com.selfhealing.cicd.docker.DockerExecutionResult;
import com.selfhealing.cicd.docker.DockerExecutionService;
import com.selfhealing.cicd.github.service.VerifiedRepairRegistry;
import com.selfhealing.cicd.rca.RepairStrategy;
import com.selfhealing.cicd.repair.PatchProposal;
import com.selfhealing.cicd.repair.RepairPlanner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class SelfHealingOrchestrationServiceTest {

    @TempDir
    Path workingDirectory;

    @BeforeEach
    void createRepository() throws Exception {
        Files.createDirectories(workingDirectory.resolve("src"));
        Files.writeString(workingDirectory.resolve("src/app.js"), "broken");
    }

    @Test
    void succeedsOnlyAfterBaselineFailsAndPatchedCopyPasses() throws Exception {
        SelfHealingFixtures fixtures = fixtures(1);
        when(fixtures.llm.propose(any())).thenReturn(fixtures.proposal);
        List<String> verifiedContent = new ArrayList<>();
        when(fixtures.docker.verify(any())).thenAnswer(invocation -> {
            Path verifiedDirectory = invocation.getArgument(0);
            verifiedContent.add(Files.readString(verifiedDirectory.resolve("src/app.js")));
            return verifiedContent.size() == 1 ? failure("baseline") : success();
        });

        SelfHealingResult result = fixtures.service.heal(request());

        assertEquals(SelfHealingResult.Status.SUCCESS, result.status());
        assertEquals(List.of("broken", "fixed"), verifiedContent);
        assertEquals("broken", Files.readString(workingDirectory.resolve("src/app.js")));
        assertNotNull(result.publicationId());
        VerifiedRepairRegistry.VerifiedRepair registered = fixtures.registry.get(result.publicationId());
        assertNotNull(registered);
        assertEquals("src/app.js", registered.filePath());
        assertEquals("fixed", registered.replacementContent());
    }

    @Test
    void sendsCurrentFileContentToRepairService() {
        SelfHealingFixtures fixtures = fixtures(1);
        when(fixtures.llm.propose(any())).thenReturn(fixtures.proposal);
        when(fixtures.docker.verify(any())).thenReturn(failure("baseline"), success());

        fixtures.service.heal(request());

        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(fixtures.llm).propose(prompt.capture());
        assertTrue(prompt.getValue().contains("Set \"filePath\" to exactly \"src/app.js\""));
        assertTrue(prompt.getValue().contains("broken"));
    }

    @Test
    void reportsUnverifiedWhenUnmodifiedRepositoryAlreadyPasses() throws Exception {
        SelfHealingFixtures fixtures = fixtures(2);
        when(fixtures.docker.verify(any())).thenReturn(success());

        SelfHealingResult result = fixtures.service.heal(request());

        assertEquals(SelfHealingResult.Status.UNVERIFIED, result.status());
        assertNull(result.publicationId());
        verify(fixtures.llm, never()).propose(any());
        assertEquals("broken", Files.readString(workingDirectory.resolve("src/app.js")));
    }

    @Test
    void reportsUnverifiedWhenRepositoryHasNoVerificationCommands() throws Exception {
        SelfHealingFixtures fixtures = fixtures(2);
        when(fixtures.docker.verify(any())).thenReturn(new DockerExecutionResult(false, -1, false, false, true,
                "", "", "NO_VERIFICATION", 1, "No pom.xml or package.json build/test script was found."));

        SelfHealingResult result = fixtures.service.heal(request());

        assertEquals(SelfHealingResult.Status.UNVERIFIED, result.status());
        verify(fixtures.llm, never()).propose(any());
        assertEquals("broken", Files.readString(workingDirectory.resolve("src/app.js")));
    }

    @Test
    void stopsWhenRepairGenerationFails() throws Exception {
        SelfHealingFixtures fixtures = fixtures(2);
        when(fixtures.docker.verify(any())).thenReturn(failure("baseline"));
        when(fixtures.llm.propose(any())).thenThrow(new LLMService.LLMServiceException("llm failed"));

        SelfHealingResult result = fixtures.service.heal(request());

        assertEquals(SelfHealingResult.Status.REPAIR_FAILED, result.status());
        assertEquals("llm failed", result.attempts().get(0).failureReason());
        verify(fixtures.docker, times(1)).verify(any());
        assertEquals("broken", Files.readString(workingDirectory.resolve("src/app.js")));
    }

    @Test
    void doesNotRetryAnInvalidProposalEvenWhenAnotherProposalCouldSucceed() throws Exception {
        SelfHealingFixtures fixtures = fixtures(3);
        when(fixtures.docker.verify(any())).thenReturn(failure("baseline"), success());
        when(fixtures.llm.propose(any()))
                .thenThrow(new LLMService.InvalidProposalException(
                        "OpenRouter response from some/model was truncated before the patch was complete."))
                .thenReturn(fixtures.proposal);

        SelfHealingResult result = fixtures.service.heal(request());

        assertEquals(SelfHealingResult.Status.REPAIR_FAILED, result.status());
        assertEquals(List.of("INVALID_PROPOSAL"),
                result.attempts().stream().map(SelfHealingAttempt::status).toList());
        assertTrue(result.attempts().get(0).failureReason().contains("truncated"));
        verify(fixtures.llm, times(1)).propose(any());
        verify(fixtures.docker, times(1)).verify(any());
        assertEquals("broken", Files.readString(workingDirectory.resolve("src/app.js")));
    }

    @Test
    void invalidProposalsAreNotRepeatedUpToTheConfiguredRetryLimit() throws Exception {
        SelfHealingFixtures fixtures = fixtures(2);
        when(fixtures.docker.verify(any())).thenReturn(failure("baseline"));
        when(fixtures.llm.propose(any())).thenThrow(new LLMService.InvalidProposalException(
                "OpenRouter returned an invalid patch proposal: LLM response was not valid JSON"));

        SelfHealingResult result = fixtures.service.heal(request());

        assertEquals(SelfHealingResult.Status.REPAIR_FAILED, result.status());
        assertEquals(1, result.attempts().size());
        assertNull(result.publicationId());
        verify(fixtures.llm, times(1)).propose(any());
        verify(fixtures.docker, times(1)).verify(any());
        assertEquals("broken", Files.readString(workingDirectory.resolve("src/app.js")));
    }

    @Test
    void rejectsNoOpPatchWithoutVerifyingIt() throws Exception {
        SelfHealingFixtures fixtures = fixtures(2);
        when(fixtures.docker.verify(any())).thenReturn(failure("baseline"));
        when(fixtures.llm.propose(any())).thenReturn(
                new PatchProposal(true, RepairStrategy.FIX_TEST, "noop", "src/app.js", "broken", "noop"));

        SelfHealingResult result = fixtures.service.heal(request());

        assertEquals(SelfHealingResult.Status.REPAIR_FAILED, result.status());
        verify(fixtures.docker, times(1)).verify(any());
        assertEquals("broken", Files.readString(workingDirectory.resolve("src/app.js")));
    }

    @Test
    void rejectsPatchForFileOtherThanTheFailingOne() {
        SelfHealingFixtures fixtures = fixtures(2);
        when(fixtures.docker.verify(any())).thenReturn(failure("baseline"));
        when(fixtures.llm.propose(any())).thenReturn(
                new PatchProposal(true, RepairStrategy.FIX_TEST, "other", "src/other.js", "fixed", "other"));

        SelfHealingResult result = fixtures.service.heal(request());

        assertEquals(SelfHealingResult.Status.REPAIR_FAILED, result.status());
        verify(fixtures.docker, times(1)).verify(any());
        assertFalse(Files.exists(workingDirectory.resolve("src/other.js")));
    }

    @Test
    void failsWithoutCallingRepairWhenLoggedFileIsNotInRepository() {
        SelfHealingFixtures fixtures = fixtures(2);

        SelfHealingResult result = fixtures.service.heal(new SelfHealingRequest(
                "npm test\nFAIL src/missing.js:3", "test/repository", workingDirectory));

        assertEquals(SelfHealingResult.Status.REPAIR_FAILED, result.status());
        verify(fixtures.llm, never()).propose(any());
        verify(fixtures.docker, never()).verify(any());
    }

    @Test
    void stopsWithControlledFailureWhenTimeBudgetIsExhaustedBeforeModelCall() throws Exception {
        LLMService llm = org.mockito.Mockito.mock(LLMService.class);
        DockerExecutionService docker = org.mockito.Mockito.mock(DockerExecutionService.class);
        when(docker.verify(any())).thenReturn(failure("baseline"));

        SelfHealingResult result = budgeted(llm, docker, 3, java.time.Duration.ZERO).heal(request());

        assertEquals(SelfHealingResult.Status.REPAIR_FAILED, result.status());
        assertTrue(result.attempts().get(0).failureReason().contains("repair time limit"));
        verify(llm, never()).propose(any());
        assertEquals("broken", Files.readString(workingDirectory.resolve("src/app.js")));
    }

    @Test
    void slowRepairServiceCannotStartAnotherAttemptAfterTheTimeBudget() throws Exception {
        LLMService llm = org.mockito.Mockito.mock(LLMService.class);
        DockerExecutionService docker = org.mockito.Mockito.mock(DockerExecutionService.class);
        when(docker.verify(any())).thenReturn(failure("baseline"), failure("attempt 1"));
        when(llm.propose(any())).thenAnswer(invocation -> {
            Thread.sleep(300);
            return new PatchProposal(true, RepairStrategy.FIX_TEST, "slow", "src/app.js", "fixed", "slow");
        });

        SelfHealingResult result = budgeted(llm, docker, 3, java.time.Duration.ofMillis(200)).heal(request());

        assertEquals(SelfHealingResult.Status.REPAIR_FAILED, result.status());
        assertEquals(List.of("VERIFICATION_FAILED", "REPAIR_FAILED"),
                result.attempts().stream().map(SelfHealingAttempt::status).toList());
        verify(llm, times(1)).propose(any());
        assertNull(result.publicationId());
        assertEquals("broken", Files.readString(workingDirectory.resolve("src/app.js")));
    }

    private SelfHealingOrchestrationService budgeted(LLMService llm, DockerExecutionService docker, int attempts,
            java.time.Duration budget) {
        return new SelfHealingOrchestrationService(new com.selfhealing.cicd.parser.LogParser(),
                new com.selfhealing.cicd.rca.RootCauseEngine(), new RepairPlanner(), new RepairPromptBuilder(), llm,
                docker, new com.selfhealing.cicd.repair.PatchApplier(), new VerifiedRepairRegistry(), attempts, budget);
    }

    @Test
    void blankLogReproducesFailureFromCheckoutAndRepairsFromThatOutput() throws Exception {
        SelfHealingFixtures fixtures = fixtures(2);
        when(fixtures.llm.propose(any())).thenReturn(fixtures.proposal);
        when(fixtures.docker.verify(any())).thenReturn(failure("baseline"), success());

        SelfHealingResult result = fixtures.service.heal(new SelfHealingRequest("  ", "test/repository",
                workingDirectory));

        assertEquals(SelfHealingResult.Status.SUCCESS, result.status());
        verify(fixtures.docker, times(2)).verify(any());
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(fixtures.llm).propose(prompt.capture());
        assertTrue(prompt.getValue().contains("FAIL src/app.js:3"));
        assertEquals("broken", Files.readString(workingDirectory.resolve("src/app.js")));
    }

    @Test
    void blankLogReportsUnverifiedWhenCheckoutDoesNotFail() throws Exception {
        SelfHealingFixtures fixtures = fixtures(2);
        when(fixtures.docker.verify(any())).thenReturn(success());

        SelfHealingResult result = fixtures.service.heal(new SelfHealingRequest("", "test/repository",
                workingDirectory));

        assertEquals(SelfHealingResult.Status.UNVERIFIED, result.status());
        verify(fixtures.llm, never()).propose(any());
        assertEquals("broken", Files.readString(workingDirectory.resolve("src/app.js")));
    }

    @Test
    void testRepairThatRewritesExpectedValueIsRejectedBeforeVerification() throws Exception {
        Files.writeString(workingDirectory.resolve("src/app.js"),
                "test('adds', () => {\n  expect(add(1, 2)).toBe(3);\n});\n");
        SelfHealingFixtures fixtures = fixtures(1);
        when(fixtures.docker.verify(any())).thenReturn(failure("baseline"));
        when(fixtures.llm.propose(any())).thenReturn(new PatchProposal(true, RepairStrategy.FIX_TEST, "weaken",
                "src/app.js", "test('adds', () => {\n  expect(add(1, 2)).toBe(-1);\n});\n", "match output"));

        SelfHealingResult result = fixtures.service.heal(request());

        assertEquals(SelfHealingResult.Status.REPAIR_FAILED, result.status());
        assertEquals("Test repairs must not remove or change existing assertions; the code under test must be fixed.",
                result.attempts().get(0).failureReason());
        verify(fixtures.docker, times(1)).verify(any());
        assertTrue(Files.readString(workingDirectory.resolve("src/app.js")).contains("toBe(3)"));
    }

    @Test
    void testRepairThatKeepsAssertionsIsAllowed() throws Exception {
        Files.writeString(workingDirectory.resolve("src/app.js"),
                "const add = (a, b) => a - b;\ntest('adds', () => {\n  expect(add(1, 2)).toBe(3);\n});\n");
        SelfHealingFixtures fixtures = fixtures(1);
        when(fixtures.docker.verify(any())).thenReturn(failure("baseline"), success());
        String repaired = "const add = (a, b) => a + b;\ntest('adds', () => {\n  expect(add(1, 2)).toBe(3);\n});\n";
        when(fixtures.llm.propose(any())).thenReturn(new PatchProposal(true, RepairStrategy.FIX_TEST, "fix add",
                "src/app.js", repaired, "fix implementation"));

        SelfHealingResult result = fixtures.service.heal(request());

        assertEquals(SelfHealingResult.Status.SUCCESS, result.status());
        assertEquals("const add = (a, b) => a - b;\ntest('adds', () => {\n  expect(add(1, 2)).toBe(3);\n});\n",
                Files.readString(workingDirectory.resolve("src/app.js")));
    }

    @Test
    void mavenJUnitFailureTargetsPomInsteadOfInventedCodeFile() throws Exception {
        Files.writeString(workingDirectory.resolve("pom.xml"),
                "<project><dependencies/></project>");
        Files.createDirectories(workingDirectory.resolve("src/test/java/com/selfhealing/fixture"));
        Files.writeString(workingDirectory.resolve("src/test/java/com/selfhealing/fixture/CalculatorTest.java"),
                "package com.selfhealing.fixture; class CalculatorTest {}");
        LLMService llm = org.mockito.Mockito.mock(LLMService.class);
        DockerExecutionService docker = org.mockito.Mockito.mock(DockerExecutionService.class);
        when(docker.verify(any())).thenReturn(new DockerExecutionResult(false, 1, false, false, true,
                "", "package org.junit does not exist", "DEPENDENCY_UNAVAILABLE", 1,
                "JUnit dependency is not declared in pom.xml."));
        SelfHealingOrchestrationService service = new SelfHealingOrchestrationService(
                new RepairPlanner(), new RepairPromptBuilder(), llm, docker,
                new VerifiedRepairRegistry(), 3);

        SelfHealingResult result = service.heal(new SelfHealingRequest(
                "[ERROR] package org.junit does not exist\n"
                        + "[ERROR] src/test/java/com/selfhealing/fixture/CalculatorTest.java:[3,8] cannot find symbol",
                "test/repository", workingDirectory));

        assertEquals(SelfHealingResult.Status.UNVERIFIED, result.status());
        verify(llm, never()).propose(any());
        assertEquals("JUnit dependency is not declared in pom.xml.",
                result.attempts().get(0).failureReason());
    }

    @Test
    void rejectsInvalidJavaPatchSyntaxBeforeVerification() throws Exception {
        Files.createDirectories(workingDirectory.resolve("src"));
        Files.writeString(workingDirectory.resolve("src/App.java"),
                "public class App { int[] values = new int[2] { 1, 2 }; }");
        LLMService llm = org.mockito.Mockito.mock(LLMService.class);
        DockerExecutionService docker = org.mockito.Mockito.mock(DockerExecutionService.class);
        when(docker.verify(any())).thenReturn(new DockerExecutionResult(false, 1, false, false, true,
                "src/App.java:1: error", "array creation with both dimension expression and initialization is illegal",
                "BUILD", 1, "Java compilation failed."));
        when(llm.propose(any())).thenReturn(new PatchProposal(true, RepairStrategy.FIX_COMPILATION,
                "invalid syntax", "src/App.java",
                "public class App { int[] values = new int[2] { 1, 2 };",
                "invalid"));
        SelfHealingOrchestrationService service = new SelfHealingOrchestrationService(
                new RepairPlanner(), new RepairPromptBuilder(), llm, docker,
                new VerifiedRepairRegistry(), 2);

        SelfHealingResult result = service.heal(new SelfHealingRequest(
                "[ERROR] src/App.java:[1,33] array creation with both dimension expression and initialization is illegal",
                "test/repository", workingDirectory));

        assertEquals(SelfHealingResult.Status.REPAIR_FAILED, result.status());
        assertTrue(result.attempts().get(0).failureReason().contains("syntactically invalid"));
        assertEquals("public class App { int[] values = new int[2] { 1, 2 }; }",
                Files.readString(workingDirectory.resolve("src/App.java")));
    }

    @Test
    void rejectsPublicClassFilenameMismatchBeforeDocker() throws Exception {
        Files.writeString(workingDirectory.resolve("code.java"),
                "public class code {\n}\n");
        LLMService llm = org.mockito.Mockito.mock(LLMService.class);
        DockerExecutionService docker = org.mockito.Mockito.mock(DockerExecutionService.class);
        when(docker.verify(any())).thenReturn(failure("baseline"));
        when(llm.propose(any())).thenReturn(new PatchProposal(true, RepairStrategy.FIX_COMPILATION,
                "rename public type", "code.java",
                "public class BankSystem {\n}\n", "bank class"));
        SelfHealingOrchestrationService service = new SelfHealingOrchestrationService(
                new RepairPlanner(), new RepairPromptBuilder(), llm, docker,
                new VerifiedRepairRegistry(), 2);

        SelfHealingResult result = service.heal(new SelfHealingRequest(
                "code.java:1: error: public class BankSystem does not match filename code.java",
                "test/repository", workingDirectory));

        assertEquals(SelfHealingResult.Status.REPAIR_FAILED, result.status());
        assertTrue(result.attempts().get(0).failureReason()
                .contains("must match filename code.java"));
        verify(docker, times(1)).verify(any());
        assertTrue(Files.readString(workingDirectory.resolve("code.java")).startsWith("public class code"));
    }

    @Test
    void testFailureSummaryWithoutFileNeverPromptsModelToInventAPath() {
        // The dashboard input behind "Missing or invalid field: filePath": FIX_TEST at 85% with no file.
        SelfHealingFixtures fixtures = fixtures(3);

        SelfHealingResult result = fixtures.service.heal(new SelfHealingRequest(
                "mvn test\nTests run: 1, Failures: 1", "test/repository", workingDirectory));

        assertEquals(SelfHealingResult.Status.REPAIR_FAILED, result.status());
        assertEquals(RepairStrategy.FIX_TEST, result.repairPlan().repairStrategy());
        assertTrue(result.attempts().get(0).failureReason()
                .startsWith("The build log does not identify an existing file in this repository to repair."));
        verify(fixtures.llm, never()).propose(any());
        verify(fixtures.docker, never()).verify(any());
    }

    @Test
    void rejectsActualProviderResponseWithInventedPath() throws Exception {
        SelfHealingFixtures fixtures = fixtures(1);
        when(fixtures.docker.verify(any())).thenReturn(failure("baseline"));
        // Shape captured from liquid/lfm-2.5-2.6b:free: a guessed, non-existent path.
        when(fixtures.llm.propose(any())).thenReturn(new PatchProposal(true, RepairStrategy.FIX_TEST,
                "Fixed failing test in CalculatorTest by correcting the assertion",
                "com.selfhealing.fixture/CalculatorTest", "public class CalculatorTest {}", "explanation"));

        SelfHealingResult result = fixtures.service.heal(request());

        assertEquals(SelfHealingResult.Status.REPAIR_FAILED, result.status());
        assertEquals("Patch must modify the file identified by the build log: src/app.js",
                result.attempts().get(0).failureReason());
        verify(fixtures.docker, times(1)).verify(any());
        assertFalse(Files.exists(workingDirectory.resolve("com.selfhealing.fixture")));
        assertEquals("broken", Files.readString(workingDirectory.resolve("src/app.js")));
    }

    @Test
    void exhaustsConfiguredRetriesWithoutWritingBackFailedPatches() throws Exception {
        SelfHealingFixtures fixtures = fixtures(2);
        when(fixtures.llm.propose(any())).thenReturn(fixtures.proposal,
                new PatchProposal(true, RepairStrategy.FIX_TEST, "second", "src/app.js", "second", "second"));
        when(fixtures.docker.verify(any())).thenReturn(failure("baseline"), failure("first"), failure("second"));

        SelfHealingResult result = fixtures.service.heal(request());

        assertEquals(SelfHealingResult.Status.RETRY_EXHAUSTED, result.status());
        assertEquals(2, result.attempts().size());
        assertNull(result.publicationId());
        assertEquals("broken", Files.readString(workingDirectory.resolve("src/app.js")));
    }

    @Test
    void retryRefinesPreviousProposalWithoutChangingTheCheckedOutRepository() throws Exception {
        SelfHealingFixtures fixtures = fixtures(3);
        when(fixtures.llm.propose(any())).thenReturn(fixtures.proposal,
                new PatchProposal(true, RepairStrategy.FIX_TEST, "second", "src/app.js", "fixed twice", "second"));
        List<String> verifiedContent = new ArrayList<>();
        when(fixtures.docker.verify(any())).thenAnswer(invocation -> {
            Path verifiedDirectory = invocation.getArgument(0);
            verifiedContent.add(Files.readString(verifiedDirectory.resolve("src/app.js")));
            return verifiedContent.size() == 3 ? success() : failure("attempt " + verifiedContent.size());
        });

        SelfHealingResult result = fixtures.service.heal(request());

        assertEquals(SelfHealingResult.Status.SUCCESS, result.status());
        assertEquals(List.of("broken", "fixed", "fixed twice"), verifiedContent);
        assertEquals("broken", Files.readString(workingDirectory.resolve("src/app.js")));
        assertEquals("fixed twice", fixtures.registry.get(result.publicationId()).replacementContent());
        ArgumentCaptor<String> prompts = ArgumentCaptor.forClass(String.class);
        verify(fixtures.llm, times(2)).propose(prompts.capture());
        assertTrue(prompts.getAllValues().get(0).contains("<<<FILE\nbroken\nFILE>>>"));
        assertTrue(prompts.getAllValues().get(1).contains("<<<FILE\nfixed\nFILE>>>"));
        assertTrue(prompts.getAllValues().get(1).contains("attempt 2"));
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
        return new SelfHealingRequest("npm test\nFAIL src/app.js:3", "test/repository", workingDirectory);
    }

    private SelfHealingFixtures fixtures(int maxAttempts) {
        LLMService llm = org.mockito.Mockito.mock(LLMService.class);
        DockerExecutionService docker = org.mockito.Mockito.mock(DockerExecutionService.class);
        VerifiedRepairRegistry registry = new VerifiedRepairRegistry();
        PatchProposal proposal = new PatchProposal(true, RepairStrategy.FIX_TEST, "fix", "src/app.js",
                "fixed", "fix explanation");
        SelfHealingOrchestrationService service = new SelfHealingOrchestrationService(new RepairPlanner(),
                new RepairPromptBuilder(), llm, docker, registry, maxAttempts);
        return new SelfHealingFixtures(service, llm, docker, registry, proposal);
    }

    private DockerExecutionResult success() {
        return new DockerExecutionResult(true, 0, true, true, true, "ok", "", null, 1, null);
    }

    private DockerExecutionResult failure(String reason) {
        return new DockerExecutionResult(false, 1, false, false, true,
                "npm test\nFAIL src/app.js:3", reason, "TEST", 1, reason);
    }

    private record SelfHealingFixtures(SelfHealingOrchestrationService service, LLMService llm,
            DockerExecutionService docker, VerifiedRepairRegistry registry, PatchProposal proposal) {
    }
}
