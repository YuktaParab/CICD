package com.selfhealing.cicd.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import com.selfhealing.cicd.parser.ErrorType;
import com.selfhealing.cicd.rca.RepairStrategy;
import com.selfhealing.cicd.repair.RepairPlan;
import org.junit.jupiter.api.Test;

class PolicyEngineTest {

    private final PolicyEngine policyEngine = new PolicyEngine();

    @Test
    void allowsOnlyHighConfidenceAutomaticRepairs() {
        PolicyDecision decision = policyEngine.evaluate(plan(0.85, RepairStrategy.FIX_COMPILATION));

        assertEquals(PolicyDecision.Status.ALLOWED, decision.status());
    }

    @Test
    void sendsLowConfidenceRepairsToManualReview() {
        PolicyDecision decision = policyEngine.evaluate(plan(0.59, RepairStrategy.FIX_COMPILATION));

        assertEquals(PolicyDecision.Status.MANUAL_REVIEW, decision.status());
    }

    @Test
    void sendsUnknownFailuresToManualReview() {
        PolicyDecision decision = policyEngine.evaluate(plan(0.90, RepairStrategy.NO_AUTOMATIC_REPAIR));

        assertEquals(PolicyDecision.Status.MANUAL_REVIEW, decision.status());
    }

    private RepairPlan plan(double confidence, RepairStrategy strategy) {
        return new RepairPlan(ErrorType.COMPILATION_ERROR, "cause", "explanation", confidence, strategy,
                List.of("evidence"), "src/App.java", 1, "context");
    }
}
