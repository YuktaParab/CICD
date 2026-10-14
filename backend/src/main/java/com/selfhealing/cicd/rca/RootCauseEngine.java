package com.selfhealing.cicd.rca;

import java.util.ArrayList;
import java.util.List;

import com.selfhealing.cicd.parser.ErrorType;
import com.selfhealing.cicd.parser.ParsedError;

public final class RootCauseEngine {

    private final RuleEngine ruleEngine = new RuleEngine();
    private final ConfidenceCalculator confidenceCalculator = new ConfidenceCalculator();

    public RootCause analyze(ParsedError parsedError) {
        FailureClassifier.Classification classification = ruleEngine.apply(parsedError);
        return new RootCause(
                parsedError == null || parsedError.errorType() == null ? ErrorType.UNKNOWN_ERROR : parsedError.errorType(),
                classification.rootCause(),
                classification.explanation(),
                confidenceCalculator.calculate(parsedError),
                classification.repairStrategy(),
                evidenceFor(parsedError));
    }

    private List<String> evidenceFor(ParsedError parsedError) {
        if (parsedError == null) {
            return List.of("No ParsedError was supplied.");
        }
        List<String> evidence = new ArrayList<>();
        addIfPresent(evidence, "Pattern: " + parsedError.evidence(), parsedError.evidence());
        addIfPresent(evidence, "Matched line: " + parsedError.matchedLine(), parsedError.matchedLine());
        addIfPresent(evidence, "Stage: " + parsedError.stage(), parsedError.stage());
        addIfPresent(evidence, "Module: " + parsedError.moduleName(), parsedError.moduleName());
        addIfPresent(evidence, "File: " + parsedError.filePath(), parsedError.filePath());
        if (parsedError.lineNumber() != null) {
            evidence.add("Line: " + parsedError.lineNumber());
        }
        return evidence.isEmpty() ? List.of("No additional evidence was extracted.") : List.copyOf(evidence);
    }

    private void addIfPresent(List<String> evidence, String formatted, String value) {
        if (value != null && !value.isBlank()) {
            evidence.add(formatted);
        }
    }
}
