package com.selfhealing.cicd.rca;

import com.selfhealing.cicd.parser.ErrorType;
import com.selfhealing.cicd.parser.ParsedError;

public final class ConfidenceCalculator {

    public double calculate(ParsedError parsedError) {
        if (parsedError == null || parsedError.errorType() == null) {
            return 0.20;
        }

        double score = 0.40;
        if (hasText(parsedError.stage()) && !"START".equals(parsedError.stage())) {
            score += 0.25;
        }
        if (hasText(parsedError.evidence()) || hasText(parsedError.matchedLine())) {
            score += 0.20;
        }
        if (hasMetadata(parsedError)) {
            score += 0.15;
        }
        if (parsedError.errorType() == ErrorType.UNKNOWN_ERROR) {
            score = Math.min(score, 0.35);
        }
        return Math.max(0.0, Math.min(1.0, score));
    }

    private boolean hasMetadata(ParsedError parsedError) {
        return hasText(parsedError.moduleName()) || hasText(parsedError.filePath())
                || parsedError.lineNumber() != null;
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
