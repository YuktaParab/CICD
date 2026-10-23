package com.selfhealing.cicd.repair;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.selfhealing.cicd.ai.PatchParser;
import com.selfhealing.cicd.rca.RepairStrategy;
import java.nio.file.Files;
import java.nio.file.FileSystemException;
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
    void rejectsSymbolicLinkTargetOutsideWorkingDirectory() throws Exception {
        Path outside = workingDirectory.getParent().resolve("outside.txt");
        Files.writeString(outside, "original");
        Path link = workingDirectory.resolve("linked.txt");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException | FileSystemException | SecurityException exception) {
            return;
        }

        assertThrows(PatchApplier.PatchApplicationException.class,
                () -> applier.apply(proposal("linked.txt", "unsafe"), workingDirectory));
        assertEquals("original", Files.readString(outside));
    }

    @Test
    void rejectsInvalidWorkingDirectory() {
        assertThrows(PatchApplier.PatchApplicationException.class,
                () -> applier.apply(proposal("app.js", "bad"), workingDirectory.resolve("missing")));
    }

    @Test
    void appliesVerifiedPatchOnlyWhenOriginalFileIsUnchanged() throws Exception {
        Path target = workingDirectory.resolve("src/app.js");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "original");
        PatchApplier.FileSnapshot snapshot = applier.snapshot(workingDirectory, "src/app.js");

        applier.applyIfUnchanged(proposal("src/app.js", "updated"), workingDirectory, snapshot);

        assertEquals("updated", Files.readString(target));
    }

    @Test
    void rejectsVerifiedPatchWhenOriginalFileChanged() throws Exception {
        Path target = workingDirectory.resolve("src/app.js");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "original");
        PatchApplier.FileSnapshot snapshot = applier.snapshot(workingDirectory, "src/app.js");
        Files.writeString(target, "user change");

        assertThrows(PatchApplier.PatchApplicationException.class,
                () -> applier.applyIfUnchanged(proposal("src/app.js", "updated"), workingDirectory, snapshot));
        assertEquals("user change", Files.readString(target));
    }

    @Test
    void rejectsVerifiedNoOpPatch() throws Exception {
        Path target = workingDirectory.resolve("src/app.js");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "same");
        PatchApplier.FileSnapshot snapshot = applier.snapshot(workingDirectory, "src/app.js");

        assertThrows(PatchApplier.PatchApplicationException.class,
                () -> applier.applyIfUnchanged(proposal("src/app.js", "same"), workingDirectory, snapshot));
    }

    private PatchProposal proposal(String filePath, String content) {
        return new PatchProposal(true, RepairStrategy.FIX_SYNTAX, "summary", filePath, content, "explanation");
    }
}
