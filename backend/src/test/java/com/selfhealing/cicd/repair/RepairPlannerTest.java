package com.selfhealing.cicd.repair;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.selfhealing.cicd.parser.ErrorType;
import com.selfhealing.cicd.parser.ParsedError;
import com.selfhealing.cicd.rca.RepairStrategy;
import com.selfhealing.cicd.rca.RootCause;
import java.util.List;
import org.junit.jupiter.api.Test;

class RepairPlannerTest {

    private final RepairPlanner planner = new RepairPlanner();

    @Test
    void mapsEveryErrorTypeToExistingStrategy() {
        for (ErrorType errorType : ErrorType.values()) {
            RootCause rootCause = new RootCause(errorType, "cause", "explanation", 0.8,
                    RepairStrategy.NO_AUTOMATIC_REPAIR, List.of("evidence"));
            RepairPlan plan = planner.plan(rootCause,
                    new ParsedError(errorType, "message", "line", "src/app.js", 4, "module", "BUILDING", 0.8,
                            "pattern"));

            assertEquals(expectedStrategy(errorType), plan.repairStrategy());
            assertEquals("src/app.js", plan.relevantFilePath());
            assertEquals(4, plan.relevantLine());
            assertEquals("line", plan.relevantContext());
        }
    }

    private RepairStrategy expectedStrategy(ErrorType errorType) {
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
}
