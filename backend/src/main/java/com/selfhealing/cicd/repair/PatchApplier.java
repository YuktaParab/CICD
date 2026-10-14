package com.selfhealing.cicd.repair;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.selfhealing.cicd.ai.PatchParser;

public final class PatchApplier {

    public Path apply(PatchProposal proposal, Path workingDirectory) {
        if (proposal == null || !proposal.success()) {
            throw new PatchApplicationException("A successful patch proposal is required.");
        }
        if (workingDirectory == null || !Files.isDirectory(workingDirectory)) {
            throw new PatchApplicationException("An existing isolated working directory is required.");
        }
        PatchParser.validateFilePath(proposal.filePath());
        Path root = workingDirectory.toAbsolutePath().normalize();
        Path target = root.resolve(proposal.filePath()).normalize();
        if (!target.startsWith(root)) {
            throw new PatchApplicationException("Patch path escapes the working directory.");
        }
        try {
            Files.createDirectories(target.getParent());
            Files.writeString(target, proposal.replacementContent(), StandardCharsets.UTF_8);
            return target;
        } catch (IOException exception) {
            throw new PatchApplicationException("Patch could not be applied.", exception);
        }
    }

    public static class PatchApplicationException extends RuntimeException {
        public PatchApplicationException(String message) {
            super(message);
        }

        public PatchApplicationException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
