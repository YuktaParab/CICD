package com.selfhealing.cicd.rca;

import java.util.List;

import com.selfhealing.cicd.parser.ErrorType;

public record RootCause(
        ErrorType errorType,
        String rootCause,
        String explanation,
        double confidence,
        RepairStrategy repairStrategy,
        List<String> evidence) {
}
