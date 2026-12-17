package com.selfhealing.cicd.docker;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DockerManagerTest {

    @TempDir
    Path workingDirectory;

    @Test
    void javacRunsOfflineWithBoundedNonExecutableClassOutput() {
        DockerConfig config = DockerConfig.javacDefaults(workingDirectory, Duration.ofMinutes(1),
                List.of("code.java"));

        List<String> command = new DockerManager().command(config, "verify", true, false);

        assertTrue(String.join(" ", command).contains("--network none"));
        assertTrue(String.join(" ", command).contains("--memory 1024m --cpus 1"));
        assertTrue(command.contains(DockerConfig.JAVAC_OUTPUT_DIRECTORY + ":rw,noexec,nosuid,size=64m"));
        String shellCommand = command.get(command.size() - 1);
        assertTrue(shellCommand.startsWith("javac "));
        assertFalse(shellCommand.contains("&&"));
    }

    @Test
    void mavenRunsDoNotGetJavacOutputMount() {
        List<String> command = new DockerManager().command(DockerConfig.mavenDefaults(workingDirectory),
                "verify", true, true);

        assertFalse(String.join(" ", command).contains(DockerConfig.JAVAC_OUTPUT_DIRECTORY));
        assertTrue(command.get(command.size() - 1).equals("mvn -o -B -DskipTests package && mvn -o -B test"));
    }
}
