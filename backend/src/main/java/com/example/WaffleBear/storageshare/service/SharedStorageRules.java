package com.example.WaffleBear.storageshare.service;

import com.example.WaffleBear.common.exception.BaseException;
import com.example.WaffleBear.common.model.BaseResponseStatus;
import com.example.WaffleBear.storageshare.model.StorageShareEnums.ApprovalType;
import com.example.WaffleBear.user.model.User;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

final class SharedStorageRules {

    static final long PARTITION_SIZE_BYTES = 100L * 1024 * 1024;
    static final long CHUNK_SIZE_BYTES = 80L * 1024 * 1024;
    static final long MIN_FINAL_PARTITION_SIZE_BYTES = 10L * 1024 * 1024;

    private SharedStorageRules() {
    }

    static String normalizeStorageName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty() || name.length() > 100) {
            throw BaseException.from(BaseResponseStatus.SHARED_STORAGE_INVALID_NAME);
        }
        return name;
    }

    static String normalizeNodeName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty() || name.length() > 200) {
            throw BaseException.from(BaseResponseStatus.FILE_NAME_WRONG);
        }
        return name;
    }

    static String normalizeFormat(String rawFormat, String originName) {
        String format = rawFormat;
        if (format == null || format.isBlank()) {
            int dot = originName.lastIndexOf('.');
            format = (dot > 0 && dot < originName.length() - 1) ? originName.substring(dot + 1) : "bin";
        }
        format = format.trim().replace(".", "").toLowerCase(Locale.ROOT);
        if (format.isEmpty() || format.length() > 20) {
            return "bin";
        }
        return format;
    }

    static String buildSharedStorageObjectKey(Long storageIdx, Long uploaderIdx, String originName) {
        String safeName = originName.replaceAll("[^A-Za-z0-9._-]", "_");
        return "shared-storage/" + storageIdx + "/" + uploaderIdx + "_" + UUID.randomUUID() + "_" + safeName;
    }

    static String normalizeOwnedSharedStorageFinalObjectKey(Long storageIdx, Long userIdx, String rawFinalObjectKey) {
        String normalized = rawFinalObjectKey == null ? "" : rawFinalObjectKey.trim();
        String expectedPrefix = "shared-storage/" + storageIdx + "/" + userIdx + "_";
        if (normalized.isEmpty()
                || !normalized.startsWith(expectedPrefix)
                || containsUnsafeObjectKeyToken(normalized)
                || normalized.contains(".part.")) {
            throw BaseException.from(BaseResponseStatus.REQUEST_ERROR);
        }
        String suffix = normalized.substring(expectedPrefix.length());
        if (suffix.isEmpty() || suffix.contains("/")) {
            throw BaseException.from(BaseResponseStatus.REQUEST_ERROR);
        }
        return normalized;
    }

    static List<String> normalizeOwnedSharedStorageChunkKeys(String finalObjectKey, List<String> rawChunkKeys) {
        if (rawChunkKeys == null || rawChunkKeys.isEmpty()) {
            return List.of();
        }

        String partPrefix = finalObjectKey + ".part.";
        List<String> normalizedKeys = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String rawKey : rawChunkKeys) {
            if (rawKey == null) {
                continue;
            }
            String trimmed = rawKey.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (!trimmed.startsWith(partPrefix) || containsUnsafeObjectKeyToken(trimmed)) {
                throw BaseException.from(BaseResponseStatus.REQUEST_ERROR);
            }
            String partIndex = trimmed.substring(partPrefix.length());
            if (!partIndex.matches("^[0-9]+$")) {
                throw BaseException.from(BaseResponseStatus.REQUEST_ERROR);
            }
            if (seen.add(trimmed)) {
                normalizedKeys.add(trimmed);
            }
        }
        return normalizedKeys;
    }

    static boolean containsUnsafeObjectKeyToken(String key) {
        if (key.contains("..") || key.contains("\\")) {
            return true;
        }
        return key.chars().anyMatch(ch -> ch < 32 || ch == 127);
    }

    static List<Long> calculateChunkSizes(long fileSize) {
        if (fileSize <= PARTITION_SIZE_BYTES) {
            return Collections.singletonList(fileSize);
        }
        List<Long> chunks = new ArrayList<>();
        long remaining = fileSize;
        while (remaining > 0L) {
            if (remaining <= CHUNK_SIZE_BYTES + MIN_FINAL_PARTITION_SIZE_BYTES) {
                chunks.add(remaining);
                break;
            }
            chunks.add(CHUNK_SIZE_BYTES);
            remaining -= CHUNK_SIZE_BYTES;
        }
        return chunks;
    }

    static ApprovalType parseApprovalType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw BaseException.from(BaseResponseStatus.REQUEST_ERROR);
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "DELETE_STORAGE" -> ApprovalType.DELETE_STORAGE;
            case "DELETE_NODE" -> ApprovalType.DELETE_NODE;
            case "REMOVE_MEMBER" -> ApprovalType.REMOVE_MEMBER;
            default -> throw BaseException.from(BaseResponseStatus.REQUEST_ERROR);
        };
    }

    static String displayName(User user) {
        if (user == null) {
            return "알 수 없음";
        }
        if (user.getName() != null && !user.getName().isBlank()) {
            return user.getName();
        }
        return user.getEmail() != null ? user.getEmail() : "사용자 #" + user.getIdx();
    }
}
