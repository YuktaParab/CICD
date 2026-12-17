package com.selfhealing.cicd.github.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Service;

@Service
public class VerifiedRepairRegistry {

    private final Map<String, VerifiedRepair> repairs = new ConcurrentHashMap<>();

    public String register(String repository, Path workingDirectory, String filePath, String content) {
        try {
            Path directory = workingDirectory.toRealPath();
            Path target = directory.resolve(filePath).normalize();
            if (!target.startsWith(directory) || !Files.isDirectory(directory)
                    || filePath == null || filePath.isBlank() || content == null) {
                return null;
            }
            String id = UUID.randomUUID().toString();
            repairs.put(id, new VerifiedRepair(id, repository, directory, filePath, content));
            return id;
        } catch (IOException | RuntimeException exception) {
            return null;
        }
    }

    public VerifiedRepair get(String id) {
        return id == null ? null : repairs.get(id);
    }

    public void remove(String id) {
        if (id != null) {
            repairs.remove(id);
        }
    }

    public record VerifiedRepair(String id, String repository, Path workingDirectory,
            String filePath, String replacementContent) {
    }
}
