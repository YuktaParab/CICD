package com.selfhealing.cicd.orchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import com.selfhealing.cicd.ai.LLMService;
import com.selfhealing.cicd.ai.RepairPromptBuilder;
import com.selfhealing.cicd.docker.DockerConfig;
import com.selfhealing.cicd.docker.DockerExecutionService;
import com.selfhealing.cicd.docker.DockerManager;
import com.selfhealing.cicd.github.service.VerifiedRepairRegistry;
import com.selfhealing.cicd.rca.RepairStrategy;
import com.selfhealing.cicd.repair.PatchProposal;
import com.selfhealing.cicd.repair.RepairPlanner;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

/**
 * Runs the full orchestration with REAL javac verification in Docker on a broken standalone Java fixture.
 * The LLM is MOCKED here so results are deterministic; real-provider runs are done separately.
 * Skipped unless Docker is running and the Java image is already present locally (never pulls images).
 */
class StandaloneJavaRepairIntegrationTest {

    private static final String PARTIAL_FIX = """
            class Calculator {
                public static int add(int a, int b) {
                    int result = a + b;
                    return missing;
                }

                public static void main(String[] args) {
                    System.out.println(add(10, 20));
                }
            }
            """;

    private static final String COMPLETE_FIX = """
            class Calculator {
                public static int add(int a, int b) {
                    int result = a + b;
                    return result;
                }

                public static void main(String[] args) {
                    System.out.println(add(10, 20));
                }
            }
            """;

    private static final String BROKEN_SOURCE = """
            class Calculator {
                public static int add(int a, int b) {
                    int result = a + b
                    return result;
                }

                public static void main(String[] args) {
                    System.out.println(add(10, 20));
                }
            }
            """;

    @TempDir
    Path root;

    private Path checkout;
    private String brokenSource;

    @BeforeAll
    static void requireLocalDockerImage() throws Exception {
        Assumptions.assumeTrue(new DockerManager().isDockerAvailable(), "Docker is not available.");
        Process inspect = new ProcessBuilder("docker", "image", "inspect", DockerConfig.JAVA_IMAGE)
                .redirectErrorStream(true).start();
        inspect.getInputStream().readAllBytes();
        Assumptions.assumeTrue(inspect.waitFor(30, TimeUnit.SECONDS) && inspect.exitValue() == 0,
                "Java image is not present locally.");
    }

    @BeforeEach
    void createCheckout() throws Exception {
        checkout = Files.createDirectories(root.resolve("owner/fixture"));
        brokenSource = BROKEN_SOURCE;
        Files.writeString(checkout.resolve("code.java"), brokenSource);
    }

    @Test
    void partialFixThatStillDoesNotCompileIsNeverReportedAsSuccess() throws Exception {
        LLMService mockedLlm = mock(LLMService.class);
        when(mockedLlm.propose(any())).thenReturn(
                proposal(PARTIAL_FIX),
                proposal(PARTIAL_FIX.replace("return missing;", "return unknown;")));

        SelfHealingResult result = service(mockedLlm).heal(new SelfHealingRequest("", "owner/fixture", checkout));

        assertNotEquals(SelfHealingResult.Status.SUCCESS, result.status());
        assertEquals(SelfHealingResult.Status.RETRY_EXHAUSTED, result.status());
        assertEquals(RepairStrategy.FIX_COMPILATION, result.repairPlan().repairStrategy());
        assertFalse(result.verification().success());
        assertEquals("BUILD", result.verification().failureStage());
        assertTrue(result.verification().stderr().contains("code.java"), result.verification().stderr());
        assertNull(result.publicationId());
        assertEquals(brokenSource, Files.readString(checkout.resolve("code.java")));
    }

    @Test
    void completeFixIsVerifiedByRealJavacWithoutChangingTheCheckout() throws Exception {
        LLMService mockedLlm = mock(LLMService.class);
        when(mockedLlm.propose(any())).thenReturn(proposal(COMPLETE_FIX));

        SelfHealingResult result = service(mockedLlm).heal(new SelfHealingRequest("", "owner/fixture", checkout));

        assertEquals(SelfHealingResult.Status.SUCCESS, result.status());
        assertEquals(RepairStrategy.FIX_COMPILATION, result.repairPlan().repairStrategy());
        assertTrue(result.verification().success());
        assertEquals(0, result.verification().exitCode());
        assertNotNull(result.publicationId());
        assertEquals(java.util.List.of("code.java"), result.verification().javaSources());
        assertEquals(brokenSource, Files.readString(checkout.resolve("code.java")));
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(mockedLlm).propose(prompt.capture());
        assertTrue(prompt.getValue().contains("code.java:3: error"), "prompt must carry the real javac output");

        Path patchedWorkspace = Files.createDirectory(root.resolve("patched"));
        Files.writeString(patchedWorkspace.resolve("code.java"), COMPLETE_FIX);
        DockerConfig config = DockerConfig.javacDefaults(
                patchedWorkspace, Duration.ofMinutes(2), java.util.List.of("code.java"));
        String compileAndRun = config.buildCommand() + " && java -cp "
                + DockerConfig.JAVAC_OUTPUT_DIRECTORY + " Calculator";
        DockerManager.DockerRunResult execution = new DockerManager().execute(
                new DockerConfig(patchedWorkspace, DockerConfig.JAVA_IMAGE, Duration.ofMinutes(2), "",
                        compileAndRun, "true", 1024, 1),
                true, false);
        assertEquals(0, execution.exitCode(), execution.stderr());
        assertEquals("30", execution.stdout().trim());
    }

    private SelfHealingOrchestrationService service(LLMService llm) {
        return new SelfHealingOrchestrationService(new RepairPlanner(), new RepairPromptBuilder(), llm,
                new DockerExecutionService(new DockerManager()), new VerifiedRepairRegistry(), 2);
    }

    private PatchProposal proposal(String content) {
        return new PatchProposal(true, RepairStrategy.FIX_COMPILATION, "mocked repair", "code.java", content,
                "mocked explanation");
    }
}
