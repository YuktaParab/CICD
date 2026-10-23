package com.selfhealing.cicd.orchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        Path canonicalDirectory = repositoryDirectory.toRealPath();
        SelfHealingOrchestrationService service = mock(SelfHealingOrchestrationService.class);
        SelfHealingResult expected = result(SelfHealingResult.Status.SUCCESS);
        when(service.heal(argThat(request -> request.workingDirectory().equals(canonicalDirectory))))
                .thenReturn(expected);
        SelfHealingController controller = new SelfHealingController(service, workspaceRoot.toString());

        ResponseEntity<?> response = controller.run(new SelfHealingRequest(
                "npm test\nFAIL src/app.js", "owner/repository", repositoryDirectory));

        assertEquals(200, response.getStatusCode().value());
        assertEquals(expected, response.getBody());
        verify(service).heal(argThat(request -> request.workingDirectory().equals(canonicalDirectory)));
    }

    @Test
    void rejectsDirectoryForDifferentRepositoryIdentifier() throws Exception {
        Path workspaceRoot = Files.createDirectory(temporaryDirectory.resolve("workspace"));
        Path selectedOwnerDirectory = Files.createDirectory(workspaceRoot.resolve("selected-owner"));
        Path selectedRepository = Files.createDirectory(selectedOwnerDirectory.resolve("selected-repository"));
        Path actualOwnerDirectory = Files.createDirectory(workspaceRoot.resolve("actual-owner"));
        Path actualRepository = Files.createDirectory(actualOwnerDirectory.resolve("actual-repository"));
        SelfHealingOrchestrationService service = mock(SelfHealingOrchestrationService.class);
        SelfHealingController controller = new SelfHealingController(service, workspaceRoot.toString());

        ResponseEntity<?> response = controller.run(new SelfHealingRequest(
                "npm test\nFAIL src/app.js", "selected-owner/selected-repository", actualRepository));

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

    private SelfHealingRequest validRequest(Path workingDirectory) {
        return new SelfHealingRequest("npm test\nFAIL src/app.js", "owner/repository", workingDirectory);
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
