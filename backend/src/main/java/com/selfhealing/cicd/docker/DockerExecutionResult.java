package com.selfhealing.cicd.docker;

import java.util.List;

public record DockerExecutionResult(
        boolean success,
        int exitCode,
        boolean buildPassed,
        boolean testsPassed,
        boolean securityPassed,
        String stdout,
        String stderr,
        String failureStage,
        long durationMs,
        String failureReason,
        List<String> javaSources,
        String verificationCommand) {

    public DockerExecutionResult {
        javaSources = javaSources == null ? List.of() : List.copyOf(javaSources);
        verificationCommand = verificationCommand == null ? "" : verificationCommand;
    }

    public DockerExecutionResult(boolean success, int exitCode, boolean buildPassed, boolean testsPassed,
            boolean securityPassed, String stdout, String stderr, String failureStage,
            long durationMs, String failureReason) {
        this(success, exitCode, buildPassed, testsPassed, securityPassed, stdout, stderr,
                failureStage, durationMs, failureReason, List.of(), "");
    }

    public DockerExecutionResult(boolean success, int exitCode, boolean buildPassed, boolean testsPassed,
            boolean securityPassed, String stdout, String stderr, String failureStage,
            long durationMs, String failureReason, List<String> javaSources) {
        this(success, exitCode, buildPassed, testsPassed, securityPassed, stdout, stderr,
                failureStage, durationMs, failureReason, javaSources, "");
    }

    public static DockerExecutionResult failure(String stage, String reason, long durationMs) {
        return new DockerExecutionResult(false, -1, false, false, false,
                "", "", stage, durationMs, reason);
    }
}
