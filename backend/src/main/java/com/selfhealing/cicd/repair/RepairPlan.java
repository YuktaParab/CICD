package com.selfhealing.cicd.repair;

import java.util.List;

import com.selfhealing.cicd.parser.ErrorType;
import com.selfhealing.cicd.rca.RepairStrategy;

public record RepairPlan(
        ErrorType errorType,
        String rootCause,
        String explanation,
        double confidence,
        RepairStrategy repairStrategy,
        List<String> evidence,
        String relevantFilePath,
        Integer relevantLine,
        String relevantContext) {
}
