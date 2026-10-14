package com.selfhealing.cicd.docker;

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
        String failureReason) {

    public static DockerExecutionResult failure(String stage, String reason, long durationMs) {
        return new DockerExecutionResult(false, -1, false, false, false,
                "", "", stage, durationMs, reason);
    }
}
