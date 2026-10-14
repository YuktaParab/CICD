package com.selfhealing.cicd.repair;

import java.util.List;

import com.selfhealing.cicd.parser.ErrorType;
import com.selfhealing.cicd.parser.ParsedError;
import com.selfhealing.cicd.rca.RepairStrategy;
import com.selfhealing.cicd.rca.RootCause;
import org.springframework.stereotype.Service;

@Service
public final class RepairPlanner {

    public RepairPlan plan(RootCause rootCause, ParsedError parsedError) {
        ErrorType errorType = rootCause == null || rootCause.errorType() == null
                ? ErrorType.UNKNOWN_ERROR
                : rootCause.errorType();
        RepairStrategy strategy = strategyFor(errorType);
        String rootCauseText = rootCause == null ? "UNKNOWN" : rootCause.rootCause();
        String explanation = rootCause == null
                ? "No deterministic root cause was supplied."
                : rootCause.explanation();
        double confidence = rootCause == null ? 0.0 : rootCause.confidence();
        List<String> evidence = rootCause == null || rootCause.evidence() == null
                ? List.of("No root-cause evidence was supplied.")
                : List.copyOf(rootCause.evidence());
        return new RepairPlan(errorType, rootCauseText, explanation, confidence, strategy, evidence,
                parsedError == null ? null : parsedError.filePath(),
                parsedError == null ? null : parsedError.lineNumber(),
                contextFor(parsedError));
    }

    private RepairStrategy strategyFor(ErrorType errorType) {
        return switch (errorType) {
            case DEPENDENCY_ERROR -> RepairStrategy.ADD_DEPENDENCY;
            case SYNTAX_ERROR -> RepairStrategy.FIX_SYNTAX;
            case COMPILATION_ERROR -> RepairStrategy.FIX_COMPILATION;
            case TEST_FAILURE -> RepairStrategy.FIX_TEST;
            case CONFIGURATION_ERROR -> RepairStrategy.FIX_CONFIGURATION;
            case ENVIRONMENT_ERROR -> RepairStrategy.FIX_ENVIRONMENT;
            case PORT_ERROR -> RepairStrategy.FIX_PORT;
            case DOCKER_ERROR -> RepairStrategy.FIX_DOCKERFILE;
            case BUILD_COMMAND_ERROR -> RepairStrategy.FIX_BUILD_COMMAND;
            case UNKNOWN_ERROR -> RepairStrategy.NO_AUTOMATIC_REPAIR;
        };
    }

    private String contextFor(ParsedError parsedError) {
        if (parsedError == null) {
            return null;
        }
        if (hasText(parsedError.matchedLine())) {
            return parsedError.matchedLine();
        }
        return parsedError.message();
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
