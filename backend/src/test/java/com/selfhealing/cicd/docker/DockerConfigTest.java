package com.selfhealing.cicd.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DockerConfigTest {

    @TempDir
    Path workingDirectory;

    @Test
    void providesNodeDefaults() {
        DockerConfig config = DockerConfig.defaults(workingDirectory);

        assertEquals("node:22-alpine", config.image());
        assertEquals("npm run build", config.buildCommand());
        assertEquals("npm test", config.testCommand());
    }

    @Test
    void rejectsInvalidTimeout() {
        assertThrows(IllegalArgumentException.class, () -> new DockerConfig(workingDirectory,
                "node:22-alpine", Duration.ZERO, "npm run build", "npm test", 1024, 1));
    }

    @Test
    void rejectsMissingWorkingDirectory() {
        assertThrows(IllegalArgumentException.class, () -> DockerConfig.defaults(workingDirectory.resolve("missing")));
    }

    @Test
    void providesMavenDefaults() {
        DockerConfig config = DockerConfig.mavenDefaults(workingDirectory);

        assertEquals("maven:3.9-eclipse-temurin-21", config.image());
        assertEquals("", config.dependencyCommand());
        assertEquals("mvn -o -B -DskipTests package", config.buildCommand());
        assertEquals("mvn -o -B test", config.testCommand());
    }

    @Test
    void providesGradleDefaultsWithSystemGradle() {
        DockerConfig config = DockerConfig.gradleDefaults(workingDirectory, Duration.ofMinutes(5));

        assertEquals(DockerConfig.GRADLE_IMAGE, config.image());
        assertEquals("gradle --no-daemon classes", config.buildCommand());
        assertEquals("gradle --no-daemon test", config.testCommand());
        assertEquals(2048, config.memoryMb());
        assertEquals(2, config.cpus());
    }
}
