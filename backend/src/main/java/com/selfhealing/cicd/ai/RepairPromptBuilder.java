package com.selfhealing.cicd.ai;

import com.selfhealing.cicd.repair.RepairPlan;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public final class RepairPromptBuilder {

    private static final int MAX_BUILD_OUTPUT_CHARS = 4_000;
    private static final Pattern RELEVANT_BUILD_DIAGNOSTIC = Pattern.compile(
            "(?i).*(?:\\berror\\b|\\bfail(?:ed|ure)?\\b|\\bexception\\b|cannot find symbol"
                    + "|incompatible types|does not exist|cannot be applied|assertionerror).*");
    private static final Pattern CODE_JAVA_DIAGNOSTIC = Pattern.compile(
            "(?i)^\\s*code\\.java:\\d+(?::\\d+)?:\\s*error:.*$");
    private static final Pattern CARET_LINE = Pattern.compile("^\\s*\\^+\\s*$");

    public String build(RepairPlan plan) {
        return build(plan, null, null);
    }

    public String build(RepairPlan plan, String targetFilePath, String currentContent) {
        return build(plan, targetFilePath, currentContent, null);
    }

    public String build(RepairPlan plan, String targetFilePath, String currentContent, String buildLog) {
        if (plan == null) {
            throw new IllegalArgumentException("Repair plan is required.");
        }
        if (targetFilePath != null && "code.java".equals(targetFilePath.replace('\\', '/'))
                && currentContent != null) {
            return standaloneJavaPrompt(currentContent, codeJavaCompilerErrors(buildLog));
        }
        String prompt = basePrompt(plan) + buildOutput(buildLog);
        if (targetFilePath == null || currentContent == null) {
            return prompt;
        }
        return prompt + """

                The file to repair is "%s". Set "filePath" to exactly "%s".
                "replacementContent" must be the complete corrected content of that file, based on its
                current content below. Keep everything that is not part of the fix unchanged.

                Current content of %s:
                <<<FILE
                %s
                FILE>>>
                """.formatted(targetFilePath, targetFilePath, targetFilePath, currentContent);
    }

    private String standaloneJavaPrompt(String source, String compilerErrors) {
                return """
                        Repair only code.java. Fix every listed compiler error while preserving unrelated behavior.

                        Target file: code.java
                        Actual compiler errors:
                        <<<ERRORS
                        %s
                        ERRORS>>>

                        Relevant source code:
                        <<<SOURCE
                        %s
                        SOURCE>>>

                        Return only this JSON object, with replacementContent containing the complete corrected file:
                        {"success":true,"strategy":"FIX_COMPILATION","summary":"short summary","filePath":"code.java","replacementContent":"complete corrected code.java","explanation":"brief reason"}
                        """.formatted(compilerErrors, source);
    }

    private String codeJavaCompilerErrors(String buildLog) {
                if (buildLog == null || buildLog.isBlank()) {
                    return "No code.java compiler diagnostics were captured.";
                }
                String[] lines = buildLog.split("\\R", -1);
                List<String> diagnostics = new ArrayList<>();
                for (int index = 0; index < lines.length; index++) {
                    if (!CODE_JAVA_DIAGNOSTIC.matcher(lines[index]).matches()) {
                        continue;
                    }
                    diagnostics.add(lines[index].strip());
                    if (index + 1 < lines.length && !lines[index + 1].isBlank()
                            && !CODE_JAVA_DIAGNOSTIC.matcher(lines[index + 1]).matches()) {
                        diagnostics.add(lines[index + 1].stripTrailing());
                    }
                    if (index + 2 < lines.length && CARET_LINE.matcher(lines[index + 2]).matches()) {
                        diagnostics.add(lines[index + 2].stripTrailing());
                    }
                }
                return diagnostics.isEmpty()
                        ? "No code.java compiler diagnostics were found in the build output."
                        : String.join("\n", diagnostics);
    }

    private String buildOutput(String buildLog) {
        if (buildLog == null || buildLog.isBlank()) {
            return "";
        }
        String[] lines = buildLog.split("\\R");
        List<String> relevantLines = new ArrayList<>();
        for (int index = 0; index < lines.length; index++) {
            if (RELEVANT_BUILD_DIAGNOSTIC.matcher(lines[index]).matches()) {
                relevantLines.add(lines[index].stripTrailing());
                if (index + 1 < lines.length && !lines[index + 1].isBlank()
                        && !isPrefixedLogLine(lines[index + 1])) {
                    relevantLines.add(lines[index + 1].stripTrailing());
                }
            }
        }
        if (relevantLines.isEmpty()) {
            return "";
        }
        String excerpt = String.join("\n", relevantLines);
        if (excerpt.length() > MAX_BUILD_OUTPUT_CHARS) {
            excerpt = excerpt.substring(excerpt.length() - MAX_BUILD_OUTPUT_CHARS);
        }
        return """

                Relevant compiler or test diagnostics:
                <<<DIAGNOSTICS
                %s
                DIAGNOSTICS>>>
                """.formatted(excerpt);
    }

    private boolean isPrefixedLogLine(String line) {
        return line.matches("^\\s*\\[(?:INFO|DEBUG|WARN|ERROR|TRACE)]\\s.*");
    }

    private String basePrompt(RepairPlan plan) {
        return """
                You are generating a proposed code repair.

                Do not execute commands.
                Do not modify files yourself.
                Do not provide shell commands.
                Return ONLY the requested JSON structure.
                Make the smallest possible change required to fix the reported issue.
                Do not change unrelated files.
                Do not remove or change existing test assertions or expected values to make a test pass.
                Do not expose secrets.
                Java repair rules:
                - A public Java class, interface, enum or record must have the same name as the target file.
                - Fix every listed compiler diagnostic in the complete source file.
                - Do not merely make an instance field or method static unless the design requirement explicitly calls for it.
                - Convert values to the declared type explicitly and safely.
                - Declare required custom exception classes or use existing project exceptions.
                - Handle checked exceptions with try-catch or a matching throws declaration.
                - Preserve unrelated methods, fields, and program behavior.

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
