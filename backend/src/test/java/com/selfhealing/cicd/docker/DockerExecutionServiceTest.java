package com.selfhealing.cicd.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DockerExecutionServiceTest {

    @TempDir
    Path workingDirectory;

    @Test
    void detectsProtectedFiles() throws Exception {
        for (String name : new String[] {".env", ".env.production", "server.pem", "server.key", "id_rsa"}) {
            Path file = workingDirectory.resolve(name);
            Files.writeString(file, "secret");
            DockerExecutionService service = new DockerExecutionService(new FakeDockerManager(true, result(0, false)));

            assertFalse(service.securityCheck(workingDirectory).passed(), name);
            Files.delete(file);
        }
    }

    @Test
    void reportsDockerUnavailable() {
        DockerExecutionService service = new DockerExecutionService(new FakeDockerManager(false, result(0, false)));

        DockerExecutionResult result = service.verify(workingDirectory);

        assertFalse(result.success());
        assertEquals("DOCKER_STARTUP", result.failureStage());
    }

    @Test
    void reportsTimeout() {
        DockerExecutionService service = new DockerExecutionService(new FakeDockerManager(true, result(-1, true)));

        DockerExecutionResult result = service.verify(workingDirectory, Duration.ofSeconds(2));

        assertFalse(result.success());
        assertEquals("TIMEOUT", result.failureStage());
    }

    @Test
    void reportsNonZeroBuildExit() throws Exception {
        Files.writeString(workingDirectory.resolve("package.json"), "{\"scripts\":{\"build\":\"vite\"}}");
        DockerExecutionService service = new DockerExecutionService(new FakeDockerManager(true, result(1, false)));

        DockerExecutionResult result = service.verify(workingDirectory);

        assertFalse(result.success());
        assertEquals("BUILD", result.failureStage());
        assertFalse(result.buildPassed());
    }

    @Test
    void detectsMavenProjectForVerification() throws Exception {
        Files.writeString(workingDirectory.resolve("pom.xml"), "<project/>");
        RecordingDockerManager docker = new RecordingDockerManager(true, result(0, false));

        DockerExecutionResult result = new DockerExecutionService(docker).verify(workingDirectory);

        assertTrue(result.success());
        assertEquals("maven:3.9-eclipse-temurin-21", docker.config.image());
        assertEquals("mvn -B test", docker.config.testCommand());
    }

    @Test
    void reportsSuccessfulVerificationAndSkipsMissingScripts() {
        DockerExecutionService service = new DockerExecutionService(new FakeDockerManager(true, result(0, false)));

        DockerExecutionResult result = service.verify(workingDirectory);

        assertTrue(result.success());
        assertTrue(result.buildPassed());
        assertTrue(result.testsPassed());
        assertTrue(result.securityPassed());
    }

    private static DockerManager.DockerRunResult result(int exitCode, boolean timedOut) {
        return new DockerManager.DockerRunResult(exitCode, "stdout", "stderr", timedOut);
    }

    private static class FakeDockerManager extends DockerManager {
        private final boolean available;
        private final DockerRunResult result;

        private FakeDockerManager(boolean available, DockerRunResult result) {
            this.available = available;
            this.result = result;
        }

        @Override
        public boolean isDockerAvailable() {
            return available;
        }

        @Override
        public DockerRunResult execute(DockerConfig config, boolean runBuild, boolean runTests) {
            return result;
        }
    }

    private static final class RecordingDockerManager extends FakeDockerManager {
        private DockerConfig config;

        private RecordingDockerManager(boolean available, DockerRunResult result) {
            super(available, result);
        }

        @Override
        public DockerRunResult execute(DockerConfig config, boolean runBuild, boolean runTests) {
            this.config = config;
            return super.execute(config, runBuild, runTests);
        }
    }
}
