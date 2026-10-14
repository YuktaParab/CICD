package com.selfhealing.cicd.orchestration;

import com.selfhealing.cicd.docker.DockerExecutionResult;
import com.selfhealing.cicd.rca.RootCause;
import com.selfhealing.cicd.repair.PatchProposal;
import com.selfhealing.cicd.repair.RepairPlan;

public record SelfHealingAttempt(
        int attemptNumber,
        String status,
        RootCause rootCause,
        RepairPlan repairPlan,
        PatchProposal patchProposal,
        DockerExecutionResult verification,
        String failureReason) {
}
