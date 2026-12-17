package com.selfhealing.cicd.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs real javac verification in Docker. Skipped unless Docker is running and the Java image is
 * already present locally, so the test suite never downloads images.
 */
class JavacVerificationIntegrationTest {

    @TempDir
    Path workingDirectory;

    @BeforeAll
    static void requireLocalDockerImage() throws Exception {
        Assumptions.assumeTrue(new DockerManager().isDockerAvailable(), "Docker is not available.");
        Process inspect = new ProcessBuilder("docker", "image", "inspect", DockerConfig.JAVA_IMAGE)
                .redirectErrorStream(true).start();
        inspect.getInputStream().readAllBytes();
        Assumptions.assumeTrue(inspect.waitFor(30, TimeUnit.SECONDS) && inspect.exitValue() == 0,
                "Java image is not present locally.");
    }

    @Test
    void passesWhenStandaloneSourcesCompile() throws Exception {
        Files.writeString(workingDirectory.resolve("code.java"), """
                class BankSystem {
                    public static void main(String[] args) {
                        System.out.println(new Account().balance());
                    }
                }
                """);
        Files.writeString(workingDirectory.resolve("Account.java"), """
                class Account {
                    double balance() { return 5.0; }
                }
                """);

        DockerExecutionResult result = verify();

        assertTrue(result.success(), result.stderr());
        assertEquals(0, result.exitCode());
        assertNoClassFilesInWorkspace();
    }

    @Test
    void failsWithCompilerDiagnosticsWhenSourcesDoNotCompile() throws Exception {
        Files.writeString(workingDirectory.resolve("code.java"), """
                class BankSystem {
                    public static void main(String[] args) {
                        int accountNumber = "ACC10492";
                    }
                }
                """);

        DockerExecutionResult result = verify();

        assertFalse(result.success());
        assertEquals("BUILD", result.failureStage());
        assertTrue((result.stdout() + result.stderr()).contains("code.java:3: error"),
                result.stdout() + result.stderr());
        assertNoClassFilesInWorkspace();
    }

    @Test
    void reproducesMissingSemicolonInCodeJavaInsideDocker() throws Exception {
        Files.writeString(workingDirectory.resolve("code.java"), """
                class Calculator {
                    public static int add(int a, int b) {
                        int result = a + b
                        return result;
                    }
                }
                """);

        DockerExecutionResult result = verify();

        assertFalse(result.success());
        assertEquals("BUILD", result.failureStage());
        assertTrue((result.stdout() + result.stderr()).contains("';' expected"),
                result.stdout() + result.stderr());
        assertEquals(java.util.List.of("code.java"), result.javaSources());
        assertNoClassFilesInWorkspace();
    }

    private DockerExecutionResult verify() {
        return new DockerExecutionService(new DockerManager()).verify(workingDirectory, Duration.ofMinutes(2));
    }

    private void assertNoClassFilesInWorkspace() throws Exception {
        try (Stream<Path> files = Files.walk(workingDirectory)) {
            assertFalse(files.anyMatch(path -> path.toString().endsWith(".class")));
        }
    }
}
