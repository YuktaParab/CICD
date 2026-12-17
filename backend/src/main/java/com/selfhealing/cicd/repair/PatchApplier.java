package com.selfhealing.cicd.repair;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import com.selfhealing.cicd.ai.PatchParser;

public final class PatchApplier {

    public Path apply(PatchProposal proposal, Path workingDirectory) {
        return write(proposal, workingDirectory, null);
    }

    public FileSnapshot snapshot(Path workingDirectory, String filePath) {
        Path target = resolveTarget(workingDirectory, filePath);
        try {
            if (!Files.exists(target)) {
                return new FileSnapshot(false, new byte[0]);
            }
            if (!Files.isRegularFile(target)) {
                throw new PatchApplicationException("Patch target must be a regular file.");
            }
            return new FileSnapshot(true, Files.readAllBytes(target));
        } catch (IOException exception) {
            throw new PatchApplicationException("Patch target could not be read.", exception);
        }
    }

    public Path applyIfUnchanged(PatchProposal proposal, Path workingDirectory, FileSnapshot expected) {
        if (expected == null) {
            throw new PatchApplicationException("An original patch snapshot is required.");
        }
        if (!expected.exists()) {
            throw new PatchApplicationException("Patch target must exist in the repository.");
        }
        Path target = resolveTarget(workingDirectory, proposal == null ? null : proposal.filePath());
        try {
            boolean exists = Files.exists(target);
            byte[] current = exists ? Files.readAllBytes(target) : new byte[0];
            if (exists != expected.exists() || !Arrays.equals(current, expected.content())) {
                throw new PatchApplicationException("The target file changed during repair; verified patch was not applied.");
            }
            byte[] replacement = replacementBytes(proposal);
            if (exists && Arrays.equals(current, replacement)) {
                throw new PatchApplicationException("The verified patch would not change the target file.");
            }
            return write(proposal, workingDirectory, expected);
        } catch (IOException exception) {
            throw new PatchApplicationException("Patch target could not be checked.", exception);
        }
    }

    private Path write(PatchProposal proposal, Path workingDirectory, FileSnapshot expected) {
        if (proposal == null || !proposal.success()) {
            throw new PatchApplicationException("A successful patch proposal is required.");
        }
        if (workingDirectory == null || !Files.isDirectory(workingDirectory)) {
            throw new PatchApplicationException("An existing isolated working directory is required.");
        }
        Path target = resolveTarget(workingDirectory, proposal.filePath());
        try {
            byte[] replacement = replacementBytes(proposal);
            Files.createDirectories(target.getParent());
            Files.write(target, replacement);
            return target;
        } catch (IOException exception) {
            throw new PatchApplicationException("Patch could not be applied.", exception);
        }
    }

    private Path resolveTarget(Path workingDirectory, String filePath) {
        if (workingDirectory == null || !Files.isDirectory(workingDirectory)) {
            throw new PatchApplicationException("An existing isolated working directory is required.");
        }
        PatchParser.validateFilePath(filePath);
        Path root;
        try {
            root = workingDirectory.toRealPath();
        } catch (IOException exception) {
            throw new PatchApplicationException("The working directory could not be resolved.", exception);
        }
        Path target = root.resolve(filePath).normalize();
        if (!target.startsWith(root)) {
            throw new PatchApplicationException("Patch path escapes the working directory.");
        }
        rejectSymbolicLinks(root, target);
        return target;
    }

    private byte[] replacementBytes(PatchProposal proposal) {
        if (proposal == null || !proposal.success()) {
            throw new PatchApplicationException("A successful patch proposal is required.");
        }
        return proposal.replacementContent().getBytes(StandardCharsets.UTF_8);
    }

    private void rejectSymbolicLinks(Path root, Path target) {
        Path current = root;
        Path relativeParent = root.relativize(target.getParent());
        for (Path segment : relativeParent) {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current)) {
                throw new PatchApplicationException("Patch path cannot contain symbolic links.");
            }
        }
        if (Files.isSymbolicLink(target)) {
            throw new PatchApplicationException("Patch target cannot be a symbolic link.");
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

    public record FileSnapshot(boolean exists, byte[] content) {
        public FileSnapshot {
            content = content == null ? new byte[0] : content.clone();
        }
    }
}
