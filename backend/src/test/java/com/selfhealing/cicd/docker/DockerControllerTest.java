package com.selfhealing.cicd.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DockerControllerTest {

    @TempDir
    Path workspaceRoot;

    @Test
    void acceptsOnlyExistingDirectoriesInsideApprovedWorkspace() throws Exception {
        Path repository = Files.createDirectories(workspaceRoot.resolve("owner/repository"));
        DockerExecutionService executionService = mock(DockerExecutionService.class);
        DockerExecutionResult expected = DockerExecutionResult.failure("DOCKER_STARTUP", "unavailable", 1);
        when(executionService.verify(repository.toRealPath(), Duration.ofSeconds(30))).thenReturn(expected);

        DockerExecutionResult actual = new DockerController(executionService, workspaceRoot.toString())
                .verify(new DockerController.VerifyRequest(repository.toString(), 30L));

        assertEquals(expected, actual);
        verify(executionService).verify(repository.toRealPath(), Duration.ofSeconds(30));
    }

    @Test
    void rejectsDirectoryTraversalOutsideApprovedWorkspace() throws Exception {
        Path outside = Files.createTempDirectory("outside-workspace");
        try {
            DockerController controller = new DockerController(mock(DockerExecutionService.class),
                    workspaceRoot.toString());

            assertThrows(IllegalArgumentException.class,
                    () -> controller.verify(new DockerController.VerifyRequest(outside.toString(), 30L)));
        } finally {
            Files.deleteIfExists(outside);
        }
    }
}
