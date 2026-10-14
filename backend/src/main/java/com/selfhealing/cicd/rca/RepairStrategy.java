package com.selfhealing.cicd.rca;

public enum RepairStrategy {
    ADD_DEPENDENCY,
    FIX_SYNTAX,
    FIX_COMPILATION,
    FIX_TEST,
    FIX_CONFIGURATION,
    FIX_ENVIRONMENT,
    FIX_PORT,
    FIX_DOCKERFILE,
    FIX_BUILD_COMMAND,
    NO_AUTOMATIC_REPAIR
}
