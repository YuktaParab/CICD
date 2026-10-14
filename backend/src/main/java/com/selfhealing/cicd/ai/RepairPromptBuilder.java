package com.selfhealing.cicd.ai;

import com.selfhealing.cicd.repair.RepairPlan;
import org.springframework.stereotype.Service;

@Service
public final class RepairPromptBuilder {

    public String build(RepairPlan plan) {
        if (plan == null) {
            throw new IllegalArgumentException("Repair plan is required.");
        }
        return """
                You are generating a proposed code repair.

                Do not execute commands.
                Do not modify files yourself.
                Do not provide shell commands.
                Return ONLY the requested JSON structure.
                Make the smallest possible change required to fix the reported issue.
                Do not change unrelated files.
                Do not expose secrets.

                Deterministic repair context:
                Error type: %s
                Root cause: %s
                Explanation: %s
                Confidence: %s
                Repair strategy: %s
                Evidence: %s
                Relevant file path: %s
                Relevant line: %s
                Relevant context: %s

                Return exactly this JSON shape:
                {
                  "success": true,
                  "strategy": "%s",
                  "summary": "short summary",
                  "filePath": "relative/path",
                  "replacementContent": "complete replacement file content",
                  "explanation": "why this proposed change addresses the issue"
                }
                """.formatted(plan.errorType(), plan.rootCause(), plan.explanation(), plan.confidence(),
                plan.repairStrategy(), plan.evidence(), plan.relevantFilePath(), plan.relevantLine(),
                plan.relevantContext(), plan.repairStrategy());
    }
}
