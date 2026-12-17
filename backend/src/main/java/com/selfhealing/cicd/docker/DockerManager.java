package com.selfhealing.cicd.docker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.stereotype.Component;

@Component
public class DockerManager {

    private static final String DOCKER_EXECUTABLE = "docker";

    public boolean isDockerAvailable() {
        return succeeds(List.of(DOCKER_EXECUTABLE, "version", "--format", "{{.Server.Version}}"));
    }

    /** True only when the image is already present locally, so verification never starts a large download. */
    public boolean isImageAvailable(String image) {
        return succeeds(List.of(DOCKER_EXECUTABLE, "image", "inspect", "--format", "{{.Id}}", image));
    }

    private boolean succeeds(List<String> command) {
        Process process = null;
        try {
            process = startProcess(command);
            readAsync(process.getInputStream());
            readAsync(process.getErrorStream());
            boolean completed = process.waitFor(15, TimeUnit.SECONDS);
            if (!completed) {
                process.destroyForcibly();
                return false;
            }
            return process.exitValue() == 0;
        } catch (IOException exception) {
            return false;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            if (process != null) {
                process.destroyForcibly();
            }
            return false;
        }
    }

    public DockerRunResult execute(DockerConfig config, boolean runBuild, boolean runTests) {
        String containerName = "self-healing-verify-" + UUID.randomUUID();
        List<String> command = command(config, containerName, runBuild, runTests);
        Process process = null;
        try {
            process = startProcess(command);
            // Drain both streams while waiting so verbose builds cannot block on a full pipe.
            CompletableFuture<String> stdout = readAsync(process.getInputStream());
            CompletableFuture<String> stderr = readAsync(process.getErrorStream());
            boolean completed = process.waitFor(config.timeout().toMillis(), TimeUnit.MILLISECONDS);
            if (!completed) {
                process.destroyForcibly();
                return new DockerRunResult(-1, output(stdout), output(stderr), true);
            }
            return new DockerRunResult(process.exitValue(), output(stdout), output(stderr), false);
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

    List<String> command(DockerConfig config, String containerName, boolean runBuild, boolean runTests) {
        String shellCommand = verificationCommand(config, runBuild, runTests);
        List<String> command = new ArrayList<>(List.of(DOCKER_EXECUTABLE, "run", "--name", containerName,
                "--network", "none",
                "--memory", config.memoryMb() + "m", "--cpus", Integer.toString(config.cpus()),
                "-v", config.workingDirectory().toAbsolutePath().normalize() + ":/workspace",
                "--tmpfs", "/workspace/.git:rw,noexec,nosuid,size=1m"));
        if (DockerConfig.JAVA_IMAGE.equals(config.image())) {
            Path mavenRepository = Path.of(System.getProperty("user.home"), ".m2", "repository");
            if (Files.isDirectory(mavenRepository)) {
                command.addAll(List.of("-v",
                        mavenRepository.toAbsolutePath().normalize() + ":/root/.m2/repository:ro"));
            }
        }
        if (DockerConfig.GRADLE_IMAGE.equals(config.image())) {
            Path gradleCache = Path.of(System.getProperty("user.home"), ".gradle", "caches");
            if (Files.isDirectory(gradleCache)) {
                command.addAll(List.of("-v",
                        gradleCache.toAbsolutePath().normalize() + ":/home/gradle/.gradle/caches:ro"));
            }
        }
        if (shellCommand.contains(DockerConfig.JAVAC_OUTPUT_DIRECTORY)) {
            // Compiled classes stay in a bounded, non-executable tmpfs and never reach the workspace.
            command.addAll(List.of("--tmpfs", DockerConfig.JAVAC_OUTPUT_DIRECTORY + ":rw,noexec,nosuid,size=64m"));
        }
        command.addAll(List.of("-w", "/workspace", config.image(), "sh", "-c", shellCommand));
        return command;
    }

    String verificationCommand(DockerConfig config, boolean runBuild, boolean runTests) {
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
        return String.join(" && ", steps);
    }

    private CompletableFuture<String> readAsync(java.io.InputStream stream) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException exception) {
                return "";
            }
        });
    }

    private String output(CompletableFuture<String> output) {
        try {
            return output.get(10, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException exception) {
            return "";
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return "";
        }
    }

    public record DockerRunResult(int exitCode, String stdout, String stderr, boolean timedOut) {
    }
}
