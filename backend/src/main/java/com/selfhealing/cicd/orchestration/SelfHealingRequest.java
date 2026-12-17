package com.selfhealing.cicd.orchestration;

import java.nio.file.Path;

public record SelfHealingRequest(String buildLog, String repository, String branch, String commitSha,
        Path workingDirectory) {

    public SelfHealingRequest(String buildLog, String repository, Path workingDirectory) {
        this(buildLog, repository, null, null, workingDirectory);
    }
}
