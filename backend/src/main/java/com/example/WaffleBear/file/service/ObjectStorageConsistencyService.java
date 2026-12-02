package com.example.WaffleBear.file.service;

import com.example.WaffleBear.config.MinioProperties;
import com.example.WaffleBear.file.FileUpDownloadRepository;
import com.example.WaffleBear.file.version.FileVersionRepository;
import com.example.WaffleBear.storageshare.repository.SharedStorageNodeRepository;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.Result;
import io.minio.messages.Item;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class ObjectStorageConsistencyService {

    private static final int DEFAULT_MAX_SCAN = 10_000;
    static final long DEFAULT_MIN_AGE_HOURS = 24L;

    private final MinioClient minioClient;
    private final MinioProperties minioProperties;
    private final FileUpDownloadRepository fileUpDownloadRepository;
    private final FileVersionRepository fileVersionRepository;
    private final FileObjectDeletionService fileObjectDeletionService;

    @Autowired(required = false)
    private SharedStorageNodeRepository sharedStorageNodeRepository;

    public StorageObjectCleanupReport findCloudOrphanObjects(int maxScan) {
        return findCloudOrphanObjects(maxScan, Duration.ofHours(DEFAULT_MIN_AGE_HOURS), Instant.now());
    }

    StorageObjectCleanupReport findCloudOrphanObjects(int maxScan, Duration minAge, Instant now) {
        Set<String> referencedObjectKeys = loadReferencedCloudObjectKeys();
        ListedObjectKeys listedObjectKeys = listCloudObjectKeys(maxScan);
        List<ListedObjectEntry> entries = listedObjectKeys.resolvedEntries();
        List<String> orphanObjectKeys = entries.stream()
                .filter(entry -> !isProtectedObjectKey(entry.objectKey()))
                .filter(entry -> !referencedObjectKeys.contains(entry.objectKey()))
                .filter(entry -> !isTooRecentToClean(entry, minAge, now))
                .map(ListedObjectEntry::objectKey)
                .toList();

        return new StorageObjectCleanupReport(
                listedObjectKeys.scannedSize(),
                referencedObjectKeys.size(),
                orphanObjectKeys,
                listedObjectKeys.truncated(),
                true,
                false
        );
    }

    public StorageObjectCleanupReport cleanupCloudOrphanObjects(int maxScan, boolean dryRun) {
        return cleanupCloudOrphanObjects(maxScan, dryRun, Duration.ofHours(DEFAULT_MIN_AGE_HOURS));
    }

    public StorageObjectCleanupReport cleanupCloudOrphanObjects(int maxScan, boolean dryRun, Duration minAge) {
        return cleanupCloudOrphanObjects(maxScan, dryRun, minAge, Instant.now());
    }

    StorageObjectCleanupReport cleanupCloudOrphanObjects(int maxScan, boolean dryRun, Duration minAge, Instant now) {
        StorageObjectCleanupReport report = findCloudOrphanObjects(maxScan, minAge, now);
        if (!dryRun && !report.orphanObjectKeys().isEmpty()) {
            fileObjectDeletionService.deleteObjects(report.orphanObjectKeys());
            return report.asExecuted();
        }
        return report;
    }

    static boolean isProtectedObjectKey(String objectKey) {
        if (!StringUtils.hasText(objectKey)) {
            return true;
        }
        String normalized = objectKey.trim();
        return normalized.startsWith("thumbnails/")
                || normalized.contains("/thumbnails/")
                || normalized.startsWith("chat/")
                || normalized.startsWith("userProfileImage/");
    }

    private boolean isTooRecentToClean(ListedObjectEntry entry, Duration minAge, Instant now) {
        if (minAge == null || minAge.isNegative() || minAge.isZero()) {
            return false;
        }
        if (entry.lastModified() == null || now == null) {
            return false;
        }
        return entry.lastModified().isAfter(now.minus(minAge));
    }

    @Transactional(readOnly = true)
    public Set<String> loadReferencedCloudObjectKeys() {
        Set<String> referencedObjectKeys = new LinkedHashSet<>();
        addNormalizedObjectKeys(referencedObjectKeys, fileUpDownloadRepository.findStoredObjectKeys());
        addNormalizedObjectKeys(referencedObjectKeys, fileVersionRepository.findStoredObjectKeys());
        if (sharedStorageNodeRepository != null) {
            addNormalizedObjectKeys(referencedObjectKeys, sharedStorageNodeRepository.findAllStoredObjectKeys());
        }
        return referencedObjectKeys;
    }

    ListedObjectKeys listCloudObjectKeys(int maxScan) {
        int scanLimit = maxScan > 0 ? maxScan : DEFAULT_MAX_SCAN;
        List<String> objectKeys = new ArrayList<>();
        List<ListedObjectEntry> entries = new ArrayList<>();
        String bucketName = minioProperties.getBucketCloud();
        if (!StringUtils.hasText(bucketName)) {
            return new ListedObjectKeys(List.of(), List.of(), false);
        }

        try {
            Iterable<Result<Item>> results = minioClient.listObjects(
                    ListObjectsArgs.builder()
                            .bucket(bucketName)
                            .recursive(true)
                            .build()
            );
            boolean truncated = false;
            for (Result<Item> result : results) {
                Item item = result.get();
                if (item == null || item.isDir() || !StringUtils.hasText(item.objectName())) {
                    continue;
                }
                if (objectKeys.size() >= scanLimit) {
                    truncated = true;
                    break;
                }
                String normalizedKey = item.objectName().trim();
                Instant lastModified = item.lastModified() != null ? item.lastModified().toInstant() : null;
                objectKeys.add(normalizedKey);
                entries.add(new ListedObjectEntry(normalizedKey, lastModified));
            }
            return new ListedObjectKeys(objectKeys, entries, truncated);
        } catch (Exception exception) {
            throw new IllegalStateException("Failed to scan cloud object storage for orphan cleanup", exception);
        }
    }

    private void addNormalizedObjectKeys(Set<String> target, Collection<String> objectKeys) {
        if (objectKeys == null) {
            return;
        }
        objectKeys.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .forEach(target::add);
    }

    record ListedObjectEntry(String objectKey, Instant lastModified) {
    }

    record ListedObjectKeys(List<String> objectKeys, List<ListedObjectEntry> entries, boolean truncated) {
        ListedObjectKeys(List<String> objectKeys, boolean truncated) {
            this(
                    objectKeys == null ? List.of() : List.copyOf(objectKeys),
                    toEntries(objectKeys),
                    truncated
            );
        }

        private static List<ListedObjectEntry> toEntries(List<String> keys) {
            if (keys == null) {
                return List.of();
            }
            return keys.stream()
                    .filter(StringUtils::hasText)
                    .map(key -> new ListedObjectEntry(key.trim(), null))
                    .toList();
        }

        List<ListedObjectEntry> resolvedEntries() {
            if (entries != null && !entries.isEmpty()) {
                return entries;
            }
            return toEntries(objectKeys);
        }

        int scannedSize() {
            if (entries != null && !entries.isEmpty()) {
                return entries.size();
            }
            return objectKeys == null ? 0 : objectKeys.size();
        }
    }

    public record StorageObjectCleanupReport(
            int scannedCount,
            int referencedCount,
            List<String> orphanObjectKeys,
            boolean truncated,
            boolean dryRun,
            boolean deleted
    ) {
        public StorageObjectCleanupReport {
            orphanObjectKeys = orphanObjectKeys == null ? List.of() : List.copyOf(orphanObjectKeys);
        }

        public int orphanCount() {
            return orphanObjectKeys.size();
        }

        StorageObjectCleanupReport asExecuted() {
            return new StorageObjectCleanupReport(
                    scannedCount,
                    referencedCount,
                    orphanObjectKeys,
                    truncated,
                    false,
                    true
            );
        }
    }
}
