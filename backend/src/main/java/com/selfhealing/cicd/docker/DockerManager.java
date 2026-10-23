package com.selfhealing.cicd.docker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.springframework.stereotype.Component;

@Component
public class DockerManager {

    private static final String DOCKER_EXECUTABLE = "docker";

    public boolean isDockerAvailable() {
        try {
            Process process = startProcess(List.of(DOCKER_EXECUTABLE, "version", "--format", "{{.Server.Version}}"));
            return process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException exception) {
            return false;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    public DockerRunResult execute(DockerConfig config, boolean runBuild, boolean runTests) {
        String containerName = "self-healing-verify-" + UUID.randomUUID();
        List<String> command = command(config, containerName, runBuild, runTests);
        Process process = null;
        try {
            process = startProcess(command);
            boolean completed = process.waitFor(config.timeout().toMillis(), TimeUnit.MILLISECONDS);
            if (!completed) {
                process.destroyForcibly();
                return new DockerRunResult(-1, read(process.getInputStream()), read(process.getErrorStream()), true);
            }
            return new DockerRunResult(process.exitValue(), read(process.getInputStream()), read(process.getErrorStream()), false);
        } catch (IOException exception) {
            return new DockerRunResult(-1, "", exception.getMessage(), false);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return new DockerRunResult(-1, "", "Docker execution was interrupted.", true);
        } finally {
            cleanup(containerName);
        }
    }

    protected Process startProcess(List<String> command) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(false);
        builder.environment().clear();
        String path = System.getenv("PATH");
        if (path != null && !path.isBlank()) {
            builder.environment().put("PATH", path);
        }
        return builder.start();
    }

    protected void cleanup(String containerName) {
        try {
            Process process = startProcess(List.of(DOCKER_EXECUTABLE, "rm", "-f", containerName));
            process.waitFor(10, TimeUnit.SECONDS);
        } catch (IOException | InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private List<String> command(DockerConfig config, String containerName, boolean runBuild, boolean runTests) {
        List<String> steps = new ArrayList<>();
        if (config.dependencyCommand() != null && !config.dependencyCommand().isBlank()) {
            steps.add(config.dependencyCommand());
        }
        if (runBuild) {
            steps.add(config.buildCommand());
        }
        if (runTests) {
            steps.add(config.testCommand());
        }
        String shellCommand = String.join(" && ", steps);
        return List.of(DOCKER_EXECUTABLE, "run", "--name", containerName, "--network", "none",
                "--memory", config.memoryMb() + "m", "--cpus", Integer.toString(config.cpus()),
                "-v", config.workingDirectory().toAbsolutePath().normalize() + ":/workspace",
                "--tmpfs", "/workspace/.git:rw,noexec,nosuid,size=1m",
                "-w", "/workspace", config.image(), "sh", "-c", shellCommand);
    }

    private String read(java.io.InputStream stream) {
        try {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            return "";
        }
    }

    public record DockerRunResult(int exitCode, String stdout, String stderr, boolean timedOut) {
    }
}
