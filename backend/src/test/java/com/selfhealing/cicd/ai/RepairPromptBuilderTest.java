package com.selfhealing.cicd.ai;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import com.selfhealing.cicd.parser.ErrorType;
import com.selfhealing.cicd.rca.RepairStrategy;
import com.selfhealing.cicd.repair.RepairPlan;
import org.junit.jupiter.api.Test;

class RepairPromptBuilderTest {

    private final RepairPromptBuilder builder = new RepairPromptBuilder();

    @Test
    void standaloneCodeJavaPromptContainsOnlyTargetDiagnosticsSourceAndResponseShape() {
        RepairPlan plan = new RepairPlan(ErrorType.COMPILATION_ERROR, "private cause", "private explanation",
                0.99, RepairStrategy.FIX_COMPILATION, List.of("private evidence"), "code.java", 23, "private context");
        String source = "class Calculator { int add(int a, int b) { return a + b } }";
        String buildLog = """
                Unrelated Maven output
                code.java:18: error: array creation with both dimension expression and initialization is illegal
                        int[] values = new int[2]{ 1, 2 };
                                              ^
                code.java:23: error: ';' expected
                        return a + b
                                   ^
                2 errors
                """;

        String prompt = builder.build(plan, "code.java", source, buildLog);

        assertTrue(prompt.contains("Target file: code.java"));
        assertTrue(prompt.contains("code.java:18: error:"));
        assertTrue(prompt.contains("code.java:23: error: ';' expected"));
        assertTrue(prompt.contains(source));
        assertTrue(prompt.contains("\"strategy\":\"FIX_COMPILATION\""));
        assertFalse(prompt.contains("Unrelated Maven output"));
        assertFalse(prompt.contains("2 errors"));
        assertFalse(prompt.contains("private cause"));
        assertFalse(prompt.contains("private evidence"));
    }

    @Test
    void includesOnlyRelevantBuildDiagnosticsAndTheTargetFile() {
        RepairPlan plan = new RepairPlan(ErrorType.COMPILATION_ERROR, "missing method", "method is undefined",
                0.9, RepairStrategy.FIX_COMPILATION, List.of("cannot find symbol"), "src/Main.java", 12,
                "Main.java:12");
        String source = "class Main { void run() { missing(); } }";
        String buildLog = """
                Downloading unrelated dependency metadata
                [INFO] Building project
                src/Main.java:12: error: cannot find symbol
                [INFO] Recompiling unrelated module
                """;

        String prompt = builder.build(plan, "src/Main.java", source, buildLog);

        assertTrue(prompt.contains("src/Main.java:12: error: cannot find symbol"));
        assertTrue(prompt.contains(source));
        assertFalse(prompt.contains("Downloading unrelated dependency metadata"));
        assertFalse(prompt.contains("Recompiling unrelated module"));
    }
}
