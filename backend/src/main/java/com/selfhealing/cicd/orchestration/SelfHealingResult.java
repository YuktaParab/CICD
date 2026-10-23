package com.selfhealing.cicd.orchestration;

import java.util.List;

import com.selfhealing.cicd.docker.DockerExecutionResult;
import com.selfhealing.cicd.rca.RootCause;
import com.selfhealing.cicd.repair.RepairPlan;

public record SelfHealingResult(
        Status status,
        RootCause rootCause,
        RepairPlan repairPlan,
        DockerExecutionResult verification,
        List<SelfHealingAttempt> attempts,
        String publicationId) {

    public enum Status {
        SUCCESS,
        NON_REPAIRABLE,
        REPAIR_FAILED,
        RETRY_EXHAUSTED,
        INVALID_REQUEST
    }

    public SelfHealingResult {
        attempts = attempts == null ? List.of() : List.copyOf(attempts);
    }

    public SelfHealingResult(Status status, RootCause rootCause, RepairPlan repairPlan,
            DockerExecutionResult verification, List<SelfHealingAttempt> attempts) {
        this(status, rootCause, repairPlan, verification, attempts, null);
    }
}
