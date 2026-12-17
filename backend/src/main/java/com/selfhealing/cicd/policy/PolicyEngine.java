package com.selfhealing.cicd.policy;

import com.selfhealing.cicd.rca.RepairStrategy;
import com.selfhealing.cicd.repair.RepairPlan;
import org.springframework.stereotype.Service;

@Service
public final class PolicyEngine {

    static final double MINIMUM_AUTOMATIC_CONFIDENCE = 0.60;

    public PolicyDecision evaluate(RepairPlan plan) {
        if (plan == null) {
            return new PolicyDecision(PolicyDecision.Status.REJECTED, "A repair plan is required.");
        }
        if (plan.repairStrategy() == null || plan.repairStrategy() == RepairStrategy.NO_AUTOMATIC_REPAIR) {
            return new PolicyDecision(PolicyDecision.Status.MANUAL_REVIEW,
                    "The failure does not have a safe automatic repair strategy.");
        }
        if (!Double.isFinite(plan.confidence()) || plan.confidence() < MINIMUM_AUTOMATIC_CONFIDENCE) {
            return new PolicyDecision(PolicyDecision.Status.MANUAL_REVIEW,
                    "Root-cause confidence is below the automatic-repair threshold.");
        }
        return new PolicyDecision(PolicyDecision.Status.ALLOWED,
                "The repair plan satisfies the automatic-repair policy.");
    }
}
