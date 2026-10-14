package com.selfhealing.cicd.repair;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.selfhealing.cicd.ai.PatchParser;
import com.selfhealing.cicd.rca.RepairStrategy;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PatchApplierTest {

    @TempDir
    Path workingDirectory;

    private final PatchApplier applier = new PatchApplier();

    @Test
    void appliesValidFileInsideWorkingDirectory() throws Exception {
        var target = applier.apply(proposal("src/app.js", "updated"), workingDirectory);

        assertEquals(workingDirectory.resolve("src/app.js").toAbsolutePath().normalize(), target);
        assertEquals("updated", Files.readString(target));
    }

    @Test
    void rejectsPathTraversal() {
        assertThrows(PatchParser.PatchValidationException.class,
                () -> applier.apply(proposal("../outside.txt", "bad"), workingDirectory));
    }

    @Test
    void rejectsAbsolutePath() {
        assertThrows(PatchParser.PatchValidationException.class,
                () -> applier.apply(proposal("C:\\outside.txt", "bad"), workingDirectory));
    }

    @Test
    void rejectsProtectedFile() {
        assertThrows(PatchParser.PatchValidationException.class,
                () -> applier.apply(proposal(".env", "secret"), workingDirectory));
    }

    @Test
    void rejectsInvalidWorkingDirectory() {
        assertThrows(PatchApplier.PatchApplicationException.class,
                () -> applier.apply(proposal("app.js", "bad"), workingDirectory.resolve("missing")));
    }

    private PatchProposal proposal(String filePath, String content) {
        return new PatchProposal(true, RepairStrategy.FIX_SYNTAX, "summary", filePath, content, "explanation");
    }
}
