package com.example.WaffleBear.file.service;

import com.example.WaffleBear.file.service.FileThumbnailService.ThumbnailPayload;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

final class ThumbnailMemoryCache {

    private final long maxCacheBytes;
    private final long maxEntryBytes;
    private final Object lock = new Object();
    private final Map<String, CachedThumbnailEntry> entries = new LinkedHashMap<>(256, 0.75f, true);
    private long currentBytes = 0L;

    ThumbnailMemoryCache(long maxCacheBytes, long maxEntryBytes) {
        this.maxCacheBytes = maxCacheBytes;
        this.maxEntryBytes = maxEntryBytes;
    }

    ThumbnailPayload get(String cacheKey, String expectedEtag) {
        if (cacheKey == null || cacheKey.isBlank()) {
            return null;
        }

        synchronized (lock) {
            CachedThumbnailEntry cached = entries.get(cacheKey);
            if (cached == null) {
                return null;
            }
            if (expectedEtag != null && !Objects.equals(cached.eTag(), expectedEtag)) {
                currentBytes = Math.max(0L, currentBytes - cached.byteLength());
                entries.remove(cacheKey);
                return null;
            }
            return new ThumbnailPayload(
                    cached.bytes(),
                    cached.contentType(),
                    cached.eTag(),
                    cached.lastModifiedEpochMillis(),
                    cached.privateNoStore()
            );
        }
    }

    void put(String cacheKey, ThumbnailPayload payload, String sourceObjectKey) {
        if (cacheKey == null
                || cacheKey.isBlank()
                || payload == null
                || payload.bytes() == null
                || payload.bytes().length == 0
                || payload.bytes().length > maxEntryBytes) {
            return;
        }

        CachedThumbnailEntry nextEntry = new CachedThumbnailEntry(
                payload.bytes(),
                payload.contentType(),
                payload.eTag(),
                payload.lastModifiedEpochMillis(),
                payload.privateNoStore(),
                sourceObjectKey
        );

        synchronized (lock) {
            CachedThumbnailEntry previous = entries.remove(cacheKey);
            if (previous != null) {
                currentBytes = Math.max(0L, currentBytes - previous.byteLength());
            }
            entries.put(cacheKey, nextEntry);
            currentBytes += nextEntry.byteLength();

            Iterator<Map.Entry<String, CachedThumbnailEntry>> iterator = entries.entrySet().iterator();
            while (currentBytes > maxCacheBytes && iterator.hasNext()) {
                Map.Entry<String, CachedThumbnailEntry> eldest = iterator.next();
                CachedThumbnailEntry removed = eldest.getValue();
                currentBytes = Math.max(0L, currentBytes - (removed != null ? removed.byteLength() : 0L));
                iterator.remove();
            }
        }
    }

    void evictByKeys(java.util.Set<String> targetKeys, java.util.Set<String> sourceKeys) {
        synchronized (lock) {
            Iterator<Map.Entry<String, CachedThumbnailEntry>> iterator = entries.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<String, CachedThumbnailEntry> entry = iterator.next();
                CachedThumbnailEntry value = entry.getValue();
                if (targetKeys.contains(entry.getKey())
                        || (value != null && sourceKeys.contains(value.sourceObjectKey()))) {
                    currentBytes = Math.max(0L, currentBytes - (value != null ? value.byteLength() : 0L));
                    iterator.remove();
                }
            }
        }
    }

    void evictByPrefixes(String cachePrefix, String rawCachePrefix) {
        synchronized (lock) {
            Iterator<Map.Entry<String, CachedThumbnailEntry>> iterator = entries.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<String, CachedThumbnailEntry> entry = iterator.next();
                String cacheKey = entry.getKey();
                CachedThumbnailEntry value = entry.getValue();
                String sourceObjectKey = value != null ? value.sourceObjectKey() : null;
                if ((cacheKey != null && (cacheKey.startsWith(cachePrefix) || cacheKey.startsWith(rawCachePrefix)))
                        || (sourceObjectKey != null && sourceObjectKey.startsWith(cachePrefix))) {
                    currentBytes = Math.max(0L, currentBytes - (value != null ? value.byteLength() : 0L));
                    iterator.remove();
                }
            }
        }
    }

    private record CachedThumbnailEntry(
            byte[] bytes,
            String contentType,
            String eTag,
            long lastModifiedEpochMillis,
            boolean privateNoStore,
            String sourceObjectKey
    ) {
        long byteLength() {
            return bytes == null ? 0L : bytes.length;
        }
    }
}
