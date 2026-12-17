package com.selfhealing.cicd.orchestration;

import java.nio.file.Path;
import java.util.List;

import com.selfhealing.cicd.docker.DockerExecutionResult;
import com.selfhealing.cicd.policy.PolicyDecision;
import com.selfhealing.cicd.rca.RootCause;
import com.selfhealing.cicd.repair.RepairPlan;

public record SelfHealingResult(
        Status status,
        RootCause rootCause,
        RepairPlan repairPlan,
        DockerExecutionResult verification,
        List<SelfHealingAttempt> attempts,
        String publicationId,
        PolicyDecision policyDecision,
        CheckoutMetadata checkout) {

    public enum Status {
        SUCCESS,
        NON_REPAIRABLE,
        REPAIR_FAILED,
        RETRY_EXHAUSTED,
        UNVERIFIED,
        MANUAL_REVIEW,
        INVALID_REQUEST
    }

    public SelfHealingResult {
        attempts = attempts == null ? List.of() : List.copyOf(attempts);
    }

    public SelfHealingResult(Status status, RootCause rootCause, RepairPlan repairPlan,
            DockerExecutionResult verification, List<SelfHealingAttempt> attempts) {
        this(status, rootCause, repairPlan, verification, attempts, null, null, null);
    }

    public SelfHealingResult(Status status, RootCause rootCause, RepairPlan repairPlan,
            DockerExecutionResult verification, List<SelfHealingAttempt> attempts, String publicationId) {
        this(status, rootCause, repairPlan, verification, attempts, publicationId, null, null);
    }

    public SelfHealingResult(Status status, RootCause rootCause, RepairPlan repairPlan,
            DockerExecutionResult verification, List<SelfHealingAttempt> attempts, String publicationId,
            PolicyDecision policyDecision) {
        this(status, rootCause, repairPlan, verification, attempts, publicationId, policyDecision, null);
    }

    public SelfHealingResult withCheckout(CheckoutMetadata metadata) {
        return new SelfHealingResult(status, rootCause, repairPlan, verification, attempts,
                publicationId, policyDecision, metadata);
    }

    public record CheckoutMetadata(String repository, String branch, String commitSha, Path workingDirectory) {
    }
}
