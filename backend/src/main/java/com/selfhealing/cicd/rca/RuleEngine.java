package com.selfhealing.cicd.rca;

import com.selfhealing.cicd.parser.ParsedError;

public final class RuleEngine {

    private final FailureClassifier classifier = new FailureClassifier();

    public FailureClassifier.Classification apply(ParsedError parsedError) {
        return classifier.classify(parsedError);
    }
}
