package com.selfhealing.cicd.orchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import com.selfhealing.cicd.docker.DockerExecutionResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.ResponseEntity;

class SelfHealingControllerTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void delegatesOnlyForCanonicalDirectoryInsideConfiguredRoot() throws Exception {
        Path workspaceRoot = Files.createDirectory(temporaryDirectory.resolve("workspace"));
        Path ownerDirectory = Files.createDirectory(workspaceRoot.resolve("owner"));
        Path repositoryDirectory = Files.createDirectory(ownerDirectory.resolve("repository"));
        SelfHealingRequest validRequest = validRequest(repositoryDirectory);
        Path canonicalDirectory = repositoryDirectory.toRealPath();
        SelfHealingOrchestrationService service = mock(SelfHealingOrchestrationService.class);
        SelfHealingResult expected = result(SelfHealingResult.Status.SUCCESS);
        when(service.heal(argThat(request -> request.workingDirectory().equals(canonicalDirectory))))
                .thenReturn(expected);
        SelfHealingController controller = new SelfHealingController(service, workspaceRoot.toString());

        ResponseEntity<?> response = controller.run(validRequest);

        assertEquals(200, response.getStatusCode().value());
        assertEquals(expected, response.getBody());
        verify(service).heal(argThat(request -> request.workingDirectory().equals(canonicalDirectory)
                && request.branch().equals(validRequest.branch())
                && request.commitSha().equals(validRequest.commitSha())));
    }

    @Test
    void rejectsDirectoryForDifferentRepositoryIdentifier() throws Exception {
        Path workspaceRoot = Files.createDirectory(temporaryDirectory.resolve("workspace"));
        Path selectedOwnerDirectory = Files.createDirectory(workspaceRoot.resolve("selected-owner"));
        Path selectedRepository = Files.createDirectory(selectedOwnerDirectory.resolve("selected-repository"));
        Path actualOwnerDirectory = Files.createDirectory(workspaceRoot.resolve("actual-owner"));
        Path actualRepository = Files.createDirectory(actualOwnerDirectory.resolve("actual-repository"));
        SelfHealingRequest actualCheckout = validRequest(actualRepository);
        SelfHealingOrchestrationService service = mock(SelfHealingOrchestrationService.class);
        SelfHealingController controller = new SelfHealingController(service, workspaceRoot.toString());

        ResponseEntity<?> response = controller.run(new SelfHealingRequest(
                "npm test\nFAIL src/app.js", "selected-owner/selected-repository",
                actualCheckout.branch(), actualCheckout.commitSha(), actualRepository));

        assertEquals(400, response.getStatusCode().value());
        assertEquals("Working directory is not allowed.", error(response));
        verifyNoInteractions(service);
    }

    @Test
    void rejectsMissingWorkspaceRootWithoutCallingService() throws Exception {
        Path repositoryDirectory = Files.createDirectory(temporaryDirectory.resolve("repository"));
        SelfHealingOrchestrationService service = mock(SelfHealingOrchestrationService.class);
        SelfHealingController controller = new SelfHealingController(service, "");

        ResponseEntity<?> response = controller.run(validRequest(repositoryDirectory));

        assertEquals(400, response.getStatusCode().value());
        assertEquals("Working directory is not allowed.", error(response));
        verifyNoInteractions(service);
    }

    @Test
    void rejectsDirectoryOutsideConfiguredRoot() throws Exception {
        Path workspaceRoot = Files.createDirectory(temporaryDirectory.resolve("workspace"));
        Path outsideDirectory = Files.createDirectory(temporaryDirectory.resolve("outside"));
        SelfHealingOrchestrationService service = mock(SelfHealingOrchestrationService.class);
        SelfHealingController controller = new SelfHealingController(service, workspaceRoot.toString());

        ResponseEntity<?> response = controller.run(validRequest(outsideDirectory));

        assertEquals(400, response.getStatusCode().value());
        assertEquals("Working directory is not allowed.", error(response));
        verifyNoInteractions(service);
    }

    @Test
    void rejectsSelectedBranchOrCommitThatDoesNotMatchTheCheckout() throws Exception {
        Path workspaceRoot = Files.createDirectory(temporaryDirectory.resolve("workspace"));
        Path repositoryDirectory = Files.createDirectories(workspaceRoot.resolve("owner/repository"));
        SelfHealingRequest valid = validRequest(repositoryDirectory);
        SelfHealingOrchestrationService service = mock(SelfHealingOrchestrationService.class);
        SelfHealingController controller = new SelfHealingController(service, workspaceRoot.toString());

        ResponseEntity<?> response = controller.run(new SelfHealingRequest(valid.buildLog(),
                valid.repository(), "another-branch", valid.commitSha(), valid.workingDirectory()));

        assertEquals(409, response.getStatusCode().value());
        assertTrue(error(response).contains("Checkout/source mismatch"));
        verifyNoInteractions(service);
    }

    @Test
    void rejectsAndPreservesDirtyCheckout() throws Exception {
        Path workspaceRoot = Files.createDirectory(temporaryDirectory.resolve("workspace"));
        Path repositoryDirectory = Files.createDirectories(workspaceRoot.resolve("owner/repository"));
        SelfHealingRequest valid = validRequest(repositoryDirectory);
        Files.writeString(repositoryDirectory.resolve("user-change.txt"), "preserve");
        SelfHealingOrchestrationService service = mock(SelfHealingOrchestrationService.class);
        SelfHealingController controller = new SelfHealingController(service, workspaceRoot.toString());

        ResponseEntity<?> response = controller.run(valid);

        assertEquals(409, response.getStatusCode().value());
        assertTrue(error(response).contains("uncommitted changes"));
        assertEquals("preserve", Files.readString(repositoryDirectory.resolve("user-change.txt")));
        verifyNoInteractions(service);
    }

    @Test
    void rejectsInvalidRequestFieldsAndDoesNotAcceptCommands() throws Exception {
        Path workspaceRoot = Files.createDirectory(temporaryDirectory.resolve("workspace"));
        Path repositoryDirectory = Files.createDirectory(workspaceRoot.resolve("repository"));
        SelfHealingOrchestrationService service = mock(SelfHealingOrchestrationService.class);
        SelfHealingController controller = new SelfHealingController(service, workspaceRoot.toString());

        ResponseEntity<?> response = controller.run(new SelfHealingRequest(
                "docker run --privileged evil-image", "owner/repository; rm -rf /", repositoryDirectory));

        assertEquals(400, response.getStatusCode().value());
        assertEquals("Invalid self-healing request.", error(response));
        verifyNoInteractions(service);
    }

    @Test
    void acceptsBlankBuildLogSoFailureIsDetectedFromCheckout() throws Exception {
        Path workspaceRoot = Files.createDirectory(temporaryDirectory.resolve("workspace"));
        Path repositoryDirectory = Files.createDirectories(workspaceRoot.resolve("owner/repository"));
        SelfHealingRequest valid = validRequest(repositoryDirectory);
        SelfHealingOrchestrationService service = mock(SelfHealingOrchestrationService.class);
        SelfHealingResult expected = new SelfHealingResult(SelfHealingResult.Status.UNVERIFIED, null, null, null,
                java.util.List.of());
        when(service.heal(org.mockito.ArgumentMatchers.any())).thenReturn(expected);
        SelfHealingController controller = new SelfHealingController(service, workspaceRoot.toString());

        ResponseEntity<?> response = controller.run(new SelfHealingRequest("", valid.repository(),
                valid.branch(), valid.commitSha(), repositoryDirectory));

        assertEquals(422, response.getStatusCode().value());
        assertEquals(expected, response.getBody());
    }

    @Test
    void rejectsSymlinkEscapeWhenSupported() throws Exception {
        Path workspaceRoot = Files.createDirectory(temporaryDirectory.resolve("workspace"));
        Path outsideDirectory = Files.createDirectory(temporaryDirectory.resolve("outside"));
        Path link = workspaceRoot.resolve("linked-repository");
        try {
            Files.createSymbolicLink(link, outsideDirectory);
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException exception) {
            return;
        }
        SelfHealingOrchestrationService service = mock(SelfHealingOrchestrationService.class);
        SelfHealingController controller = new SelfHealingController(service, workspaceRoot.toString());

        ResponseEntity<?> response = controller.run(validRequest(link));

        assertEquals(400, response.getStatusCode().value());
        assertEquals("Working directory is not allowed.", error(response));
        verifyNoInteractions(service);
    }

    @Test
    void returnsGenericServerErrorWithoutLeakingExceptionDetails() throws Exception {
        Path workspaceRoot = Files.createDirectory(temporaryDirectory.resolve("workspace"));
        Path ownerDirectory = Files.createDirectory(workspaceRoot.resolve("owner"));
        Path repositoryDirectory = Files.createDirectory(ownerDirectory.resolve("repository"));
        SelfHealingOrchestrationService service = mock(SelfHealingOrchestrationService.class);
        when(service.heal(org.mockito.ArgumentMatchers.any())).thenThrow(
                new IllegalStateException("C:\\secret\\api-key=do-not-return"));
        SelfHealingController controller = new SelfHealingController(service, workspaceRoot.toString());

        ResponseEntity<?> response = controller.run(validRequest(repositoryDirectory));

        assertEquals(500, response.getStatusCode().value());
        assertEquals("Self-healing service is unavailable.", error(response));
        assertFalse(error(response).contains("secret"));
        assertFalse(error(response).contains("api-key"));
    }

    @Test
    void returnsStructuredRepairFailureForFrontendToDisplay() throws Exception {
        Path workspaceRoot = Files.createDirectory(temporaryDirectory.resolve("workspace"));
        Path ownerDirectory = Files.createDirectory(workspaceRoot.resolve("owner"));
        Path repositoryDirectory = Files.createDirectory(ownerDirectory.resolve("repository"));
        SelfHealingOrchestrationService service = mock(SelfHealingOrchestrationService.class);
        SelfHealingResult expected = result(SelfHealingResult.Status.REPAIR_FAILED);
        when(service.heal(org.mockito.ArgumentMatchers.any())).thenReturn(expected);
        SelfHealingController controller = new SelfHealingController(service, workspaceRoot.toString());

        ResponseEntity<?> response = controller.run(validRequest(repositoryDirectory));

        assertEquals(422, response.getStatusCode().value());
        assertEquals(expected, response.getBody());
    }

    private SelfHealingRequest validRequest(Path workingDirectory) throws Exception {
        if (!Files.exists(workingDirectory.resolve(".git"))) {
            runGit(workingDirectory, "init", "-b", "main");
            runGit(workingDirectory, "config", "user.name", "Test");
            runGit(workingDirectory, "config", "user.email", "test@example.com");
            Files.writeString(workingDirectory.resolve("README.md"), "fixture");
            runGit(workingDirectory, "add", ".");
            runGit(workingDirectory, "commit", "-m", "fixture");
        }
        String branch = gitOutput(workingDirectory, "rev-parse", "--abbrev-ref", "HEAD");
        String commitSha = gitOutput(workingDirectory, "rev-parse", "HEAD");
        return new SelfHealingRequest("npm test\nFAIL src/app.js",
                "owner/repository", branch, commitSha, workingDirectory);
    }

    private void runGit(Path directory, String... arguments) throws Exception {
        java.util.List<String> command = new java.util.ArrayList<>();
        command.add("git");
        command.add("-C");
        command.add(directory.toString());
        command.addAll(java.util.List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS), "git command timed out");
        assertEquals(0, process.exitValue(),
                new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
    }

    private String gitOutput(Path directory, String... arguments) throws Exception {
        java.util.List<String> command = new java.util.ArrayList<>();
        command.add("git");
        command.add("-C");
        command.add(directory.toString());
        command.addAll(java.util.List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS), "git command timed out");
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, process.exitValue(), output);
        return output.trim();
    }

    private SelfHealingResult result(SelfHealingResult.Status status) {
        return new SelfHealingResult(status, null, null,
                new DockerExecutionResult(true, 0, true, true, true, "", "", null, 1, null),
                List.of());
    }

    @SuppressWarnings("unchecked")
    private String error(ResponseEntity<?> response) {
        return ((java.util.Map<String, String>) response.getBody()).get("error");
    }
}
