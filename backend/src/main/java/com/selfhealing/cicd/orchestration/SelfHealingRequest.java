package com.selfhealing.cicd.orchestration;

import java.nio.file.Path;

public record SelfHealingRequest(String buildLog, String repository, Path workingDirectory) {
}
