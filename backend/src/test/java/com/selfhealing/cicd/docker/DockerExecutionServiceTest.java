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
    void reportsDockerUnavailable() throws Exception {
        Files.writeString(workingDirectory.resolve("pom.xml"), "<project/>");
        DockerExecutionService service = new DockerExecutionService(new FakeDockerManager(false, result(0, false)));

        DockerExecutionResult result = service.verify(workingDirectory);

        assertFalse(result.success());
        assertEquals("DOCKER_STARTUP", result.failureStage());
    }

    @Test
    void reportsTimeout() throws Exception {
        Files.writeString(workingDirectory.resolve("pom.xml"), "<project/>");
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
        assertEquals("mvn -o -B test", docker.config.testCommand());
        assertTrue(docker.config.buildCommand().contains("mvn -o"));
    }

    @Test
    void reportsMissingJUnitDependencyInsteadOfMisclassifyingItAsSourceCode() throws Exception {
        Files.writeString(workingDirectory.resolve("pom.xml"), "<project><dependencies/></project>");
        Files.createDirectories(workingDirectory.resolve("src/test/java/com/selfhealing/fixture"));
        Files.writeString(workingDirectory.resolve("src/test/java/com/selfhealing/fixture/CalculatorTest.java"),
                "package com.selfhealing.fixture; class CalculatorTest {}");
        DockerExecutionService service = new DockerExecutionService(new FakeDockerManager(true,
                new DockerManager.DockerRunResult(1, "",
                        "[ERROR] package org.junit does not exist\n[ERROR] cannot find symbol", false)));

        DockerExecutionResult result = service.verify(workingDirectory);

        assertFalse(result.success());
        assertEquals("DEPENDENCY_UNAVAILABLE", result.failureStage());
        assertTrue(result.failureReason().contains("JUnit dependency"));
    }

    @Test
    void failsClosedWhenThereIsNothingToVerify() throws Exception {
        Files.writeString(workingDirectory.resolve("README.md"), "# Notes");
        RecordingDockerManager docker = new RecordingDockerManager(true, result(0, false));

        DockerExecutionResult result = new DockerExecutionService(docker).verify(workingDirectory);

        assertFalse(result.success());
        assertFalse(result.buildPassed());
        assertFalse(result.testsPassed());
        assertEquals("NO_VERIFICATION", result.failureStage());
        assertEquals(null, docker.config);
    }

    @Test
    void compilesStandaloneJavaSourcesWithJavacOnly() throws Exception {
        Files.writeString(workingDirectory.resolve("code.java"), "class Code {}");
        Files.createDirectories(workingDirectory.resolve("bank"));
        Files.writeString(workingDirectory.resolve("bank/Account.java"), "package bank; class Account {}");
        Files.createDirectories(workingDirectory.resolve("target/generated"));
        Files.writeString(workingDirectory.resolve("target/generated/Stale.java"), "class Stale {}");
        RecordingDockerManager docker = new RecordingDockerManager(true, result(0, false));

        DockerExecutionResult result = new DockerExecutionService(docker).verify(workingDirectory);

        assertTrue(result.success());
        assertTrue(result.buildPassed());
        assertFalse(result.testsPassed());
        assertEquals(DockerConfig.JAVA_IMAGE, docker.config.image());
        assertEquals("", docker.config.dependencyCommand());
        assertTrue(docker.runBuild);
        assertFalse(docker.runTests);
        String command = docker.config.buildCommand();
        assertTrue(command.startsWith("javac "));
        assertTrue(command.contains("-proc:none"));
        assertTrue(command.contains("-d " + DockerConfig.JAVAC_OUTPUT_DIRECTORY));
        assertTrue(command.endsWith("'bank/Account.java' 'code.java'"));
        assertEquals(java.util.List.of("bank/Account.java", "code.java"), result.javaSources());
        assertEquals(command, result.verificationCommand());
        assertFalse(command.contains("Stale.java"));
    }

    @Test
    void detectsCodeJavaEvenWhenNoJavaBuildFileExistsAlongsidePackageJson() throws Exception {
        Files.writeString(workingDirectory.resolve("package.json"), "{\"scripts\":{\"start\":\"node app.js\"}}");
        Files.writeString(workingDirectory.resolve("code.java"), "class Code {}");
        RecordingDockerManager docker = new RecordingDockerManager(true, result(0, false));

        DockerExecutionResult result = new DockerExecutionService(docker).verify(workingDirectory);

        assertTrue(result.success());
        assertEquals(java.util.List.of("code.java"), result.javaSources());
        assertEquals(DockerConfig.JAVA_IMAGE, docker.config.image());
    }

    @Test
    void doesNotUseAnUnrelatedJavaFileWhenExpectedCodeJavaIsMissing() throws Exception {
        Files.writeString(workingDirectory.resolve("package.json"), "{\"scripts\":{\"start\":\"node app.js\"}}");
        Files.writeString(workingDirectory.resolve("Calculator.java"), "class Calculator {}");
        RecordingDockerManager docker = new RecordingDockerManager(true, result(0, false));

        DockerExecutionResult result = new DockerExecutionService(docker).verify(workingDirectory);

        assertFalse(result.success());
        assertEquals("NO_VERIFICATION", result.failureStage());
        assertTrue(result.failureReason().contains("expected standalone Java source code.java"));
        assertEquals(null, docker.config);
    }

    @Test
    void reportsJavaCompilationErrorAsBuildFailure() throws Exception {
        Files.writeString(workingDirectory.resolve("code.java"), "class Code { int x = \"text\"; }");
        DockerExecutionService service = new DockerExecutionService(new FakeDockerManager(true,
                new DockerManager.DockerRunResult(1, "", "code.java:1: error: incompatible types", false)));

        DockerExecutionResult result = service.verify(workingDirectory);

        assertFalse(result.success());
        assertFalse(result.buildPassed());
        assertEquals("BUILD", result.failureStage());
        assertEquals("Java compilation (javac) failed.", result.failureReason());
        assertTrue(result.stderr().contains("code.java:1: error"));
    }

    @Test
    void standaloneJavaMissingSemicolonIsReportedAsSourceCompilationFailure() throws Exception {
        Files.writeString(workingDirectory.resolve("code.java"),
                "class Code { void run() { int value = 1 } }");
        DockerExecutionService service = new DockerExecutionService(new FakeDockerManager(true,
                new DockerManager.DockerRunResult(1, "",
                        "code.java:1: error: ';' expected", false)));

        DockerExecutionResult result = service.verify(workingDirectory);

        assertFalse(result.success());
        assertEquals("BUILD", result.failureStage());
        assertTrue(result.stderr().contains("';' expected"));
    }

    @Test
    void reportsJavaCompilationTimeout() throws Exception {
        Files.writeString(workingDirectory.resolve("code.java"), "class Code {}");
        DockerExecutionService service = new DockerExecutionService(new FakeDockerManager(true, result(-1, true)));

        DockerExecutionResult result = service.verify(workingDirectory, Duration.ofSeconds(2));

        assertFalse(result.success());
        assertEquals("TIMEOUT", result.failureStage());
    }

    @Test
    void failsFastWithPullHintWhenImageIsMissingInsteadOfDownloading() throws Exception {
        Files.writeString(workingDirectory.resolve("code.java"), "class Code {}");
        FakeDockerManager docker = new FakeDockerManager(true, result(0, false));
        docker.imageAvailable = false;

        DockerExecutionResult result = new DockerExecutionService(docker).verify(workingDirectory);

        assertFalse(result.success());
        assertEquals("DOCKER_STARTUP", result.failureStage());
        assertEquals("Docker image maven:3.9-eclipse-temurin-21 is not available locally. "
                + "Run: docker pull maven:3.9-eclipse-temurin-21", result.failureReason());
        assertFalse(docker.executed);
    }

    @Test
    void reportsDockerUnavailableForJavaSources() throws Exception {
        Files.writeString(workingDirectory.resolve("code.java"), "class Code {}");
        DockerExecutionService service = new DockerExecutionService(new FakeDockerManager(false, result(0, false)));

        DockerExecutionResult result = service.verify(workingDirectory);

        assertFalse(result.success());
        assertEquals("DOCKER_STARTUP", result.failureStage());
    }

    @Test
    void refusesJavaSourcesWithUnsafeNames() throws Exception {
        Files.writeString(workingDirectory.resolve("my code.java"), "class Code {}");
        RecordingDockerManager docker = new RecordingDockerManager(true, result(0, false));

        DockerExecutionResult result = new DockerExecutionService(docker).verify(workingDirectory);

        assertFalse(result.success());
        assertEquals("NO_VERIFICATION", result.failureStage());
        assertEquals(null, docker.config);
    }

    @Test
    void refusesGradleProjectsInsteadOfCompilingWithoutDependencies() throws Exception {
        Files.writeString(workingDirectory.resolve("build.gradle"), "plugins { id 'java' }");
        Files.writeString(workingDirectory.resolve("App.java"), "class App {}");
        RecordingDockerManager docker = new RecordingDockerManager(true, result(0, false));

        DockerExecutionResult result = new DockerExecutionService(docker).verify(workingDirectory);

        assertTrue(result.success());
        assertEquals(DockerConfig.GRADLE_IMAGE, docker.config.image());
        assertTrue(docker.config.buildCommand().contains("gradle"));
        assertTrue(docker.config.testCommand().contains("test"));
        assertTrue(docker.runBuild);
        assertTrue(docker.runTests);
    }

    @Test
    void standaloneJavaWithTestSourcesCompilesProductionOnlyAndReportsTestsNotRun() throws Exception {
        Files.writeString(workingDirectory.resolve("code.java"), "class App { int value = 1; }");
        Files.createDirectories(workingDirectory.resolve("src/test/java/demo"));
        Files.writeString(workingDirectory.resolve("src/test/java/demo/AppTest.java"),
                "package demo; class AppTest {}");
        RecordingDockerManager docker = new RecordingDockerManager(true, result(0, false));

        DockerExecutionResult result = new DockerExecutionService(docker).verify(workingDirectory);

        assertTrue(result.success());
        assertTrue(result.buildPassed());
        assertFalse(result.testsPassed());
        assertTrue(result.failureReason().contains("test sources were not executed"));
        assertEquals(DockerConfig.JAVA_IMAGE, docker.config.image());
        assertFalse(docker.config.buildCommand().contains("AppTest.java"));
    }

    @Test
    void standaloneJavaTestOnlyProjectReportsNoRunnableBuildConfiguration() throws Exception {
        Files.createDirectories(workingDirectory.resolve("src/test/java/demo"));
        Files.writeString(workingDirectory.resolve("src/test/java/demo/AppTest.java"),
                "package demo; class AppTest {}");
        RecordingDockerManager docker = new RecordingDockerManager(true, result(0, false));

        DockerExecutionResult result = new DockerExecutionService(docker).verify(workingDirectory);

        assertFalse(result.success());
        assertEquals("NO_VERIFICATION", result.failureStage());
        assertTrue(result.failureReason().contains("expected standalone Java source code.java"));
        assertEquals(null, docker.config);
    }

    @Test
    void runsMavenPackageAndJUnitTestsWhenMavenProjectHasTestSources() throws Exception {
        Files.writeString(workingDirectory.resolve("pom.xml"), """
                <project>
                  <dependencies>
                    <dependency>
                      <groupId>org.junit.jupiter</groupId>
                      <artifactId>junit-jupiter</artifactId>
                      <version>5.10.2</version>
                      <scope>test</scope>
                    </dependency>
                  </dependencies>
                </project>
                """);
        Files.writeString(workingDirectory.resolve("App.java"), "class App {}");
        Files.createDirectories(workingDirectory.resolve("src/test/java/demo"));
        Files.writeString(workingDirectory.resolve("src/test/java/demo/AppTest.java"),
                "package demo; import org.junit.jupiter.api.Test; class AppTest { @Test void runs() {} }");
        RecordingDockerManager docker = new RecordingDockerManager(true, result(0, false));

        DockerExecutionResult result = new DockerExecutionService(docker).verify(workingDirectory);

        assertTrue(result.success());
        assertEquals("mvn -o -B -DskipTests package", docker.config.buildCommand());
        assertEquals("mvn -o -B test", docker.config.testCommand());
        assertEquals("mvn -o -B -DskipTests package && mvn -o -B test",
                result.verificationCommand());
        assertTrue(docker.runBuild);
        assertTrue(docker.runTests);
    }

    @Test
    void failsClosedForPackageWithoutBuildOrTestScripts() throws Exception {
        Files.writeString(workingDirectory.resolve("package.json"), "{\"scripts\":{\"start\":\"node index.js\"}}");
        DockerExecutionService service = new DockerExecutionService(new FakeDockerManager(true, result(0, false)));

        DockerExecutionResult result = service.verify(workingDirectory);

        assertFalse(result.success());
        assertEquals("NO_VERIFICATION", result.failureStage());
    }

    @Test
    void reportsSuccessfulVerificationWhenTestScriptPasses() throws Exception {
        Files.writeString(workingDirectory.resolve("package.json"), "{\"scripts\":{\"test\":\"node test.js\"}}");
        DockerExecutionService service = new DockerExecutionService(new FakeDockerManager(true, result(0, false)));

        DockerExecutionResult result = service.verify(workingDirectory);

        assertTrue(result.success());
        assertTrue(result.testsPassed());
        assertTrue(result.securityPassed());
    }

    private static DockerManager.DockerRunResult result(int exitCode, boolean timedOut) {
        return new DockerManager.DockerRunResult(exitCode, "stdout", "stderr", timedOut);
    }

    private static class FakeDockerManager extends DockerManager {
        private final boolean available;
        private final DockerRunResult result;
        private boolean imageAvailable = true;
        private boolean executed;

        private FakeDockerManager(boolean available, DockerRunResult result) {
            this.available = available;
            this.result = result;
        }

        @Override
        public boolean isDockerAvailable() {
            return available;
        }

        @Override
        public boolean isImageAvailable(String image) {
            return imageAvailable;
        }

        @Override
        public DockerRunResult execute(DockerConfig config, boolean runBuild, boolean runTests) {
            executed = true;
            return result;
        }
    }

    private static final class RecordingDockerManager extends FakeDockerManager {
        private DockerConfig config;
        private boolean runBuild;
        private boolean runTests;

        private RecordingDockerManager(boolean available, DockerRunResult result) {
            super(available, result);
        }

        @Override
        public DockerRunResult execute(DockerConfig config, boolean runBuild, boolean runTests) {
            this.config = config;
            this.runBuild = runBuild;
            this.runTests = runTests;
            return super.execute(config, runBuild, runTests);
        }
    }
}
