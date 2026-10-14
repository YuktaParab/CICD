package com.selfhealing.cicd.rca;

import com.selfhealing.cicd.parser.ErrorType;
import com.selfhealing.cicd.parser.ParsedError;

public final class FailureClassifier {

    public Classification classify(ParsedError parsedError) {
        ErrorType errorType = parsedError == null || parsedError.errorType() == null
                ? ErrorType.UNKNOWN_ERROR
                : parsedError.errorType();
        return switch (errorType) {
            case DEPENDENCY_ERROR -> new Classification("Missing dependency",
                    "A required package or module could not be resolved.", RepairStrategy.ADD_DEPENDENCY);
            case SYNTAX_ERROR -> new Classification("Invalid source syntax",
                    "The source contains syntax that the language parser cannot accept.", RepairStrategy.FIX_SYNTAX);
            case COMPILATION_ERROR -> new Classification("Source compilation failure",
                    "The source could not be compiled successfully.", RepairStrategy.FIX_COMPILATION);
            case TEST_FAILURE -> new Classification("Failing test or assertion",
                    "A test execution or assertion reported a failure.", RepairStrategy.FIX_TEST);
            case CONFIGURATION_ERROR -> new Classification("Invalid or missing configuration",
                    "Required application configuration is missing or invalid.", RepairStrategy.FIX_CONFIGURATION);
            case ENVIRONMENT_ERROR -> new Classification("Missing environment requirement",
                    "The runtime environment is missing a required variable or capability.", RepairStrategy.FIX_ENVIRONMENT);
            case PORT_ERROR -> new Classification("Port conflict",
                    "The requested network port is already in use.", RepairStrategy.FIX_PORT);
            case DOCKER_ERROR -> new Classification("Dockerfile or container build problem",
                    "The container image build could not complete.", RepairStrategy.FIX_DOCKERFILE);
            case BUILD_COMMAND_ERROR -> new Classification("Missing or invalid build command",
                    "The requested build command or npm script is unavailable.", RepairStrategy.FIX_BUILD_COMMAND);
            case UNKNOWN_ERROR -> new Classification("UNKNOWN",
                    "The log does not provide enough recognized evidence for automatic classification.",
                    RepairStrategy.NO_AUTOMATIC_REPAIR);
        };
    }

    public record Classification(String rootCause, String explanation, RepairStrategy repairStrategy) {
    }
}
