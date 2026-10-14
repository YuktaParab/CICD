package com.selfhealing.cicd.repair;

import com.selfhealing.cicd.rca.RepairStrategy;

public record PatchProposal(
        boolean success,
        RepairStrategy strategy,
        String summary,
        String filePath,
        String replacementContent,
        String explanation) {
}
