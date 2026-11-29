package com.example.WaffleBear.file.upload;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.Optional;

@Service
public class VaultUploadSessionStore {

    private static final String KEY_PREFIX = "fileinnout:upload:vault-session:";
    private static final long MIN_TTL_SECONDS = 60L;

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public VaultUploadSessionStore(
            @Qualifier("stringRedisTemplate") StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public void save(VaultUploadSession session, long ttlSeconds) {
        if (session == null || !StringUtils.hasText(session.finalObjectKey())) {
            throw new IllegalArgumentException("VaultUploadSession and finalObjectKey must not be empty");
        }
        String key = sessionKey(session.finalObjectKey());
        String serialized;
        try {
            serialized = objectMapper.writeValueAsString(session);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Failed to serialize VaultUploadSession", exception);
        }
        redisTemplate.opsForValue().set(key, serialized, Duration.ofSeconds(Math.max(MIN_TTL_SECONDS, ttlSeconds)));
    }

    public Optional<VaultUploadSession> find(String finalObjectKey) {
        if (!StringUtils.hasText(finalObjectKey)) {
            return Optional.empty();
        }
        String serialized = redisTemplate.opsForValue().get(sessionKey(finalObjectKey));
        if (!StringUtils.hasText(serialized)) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(objectMapper.readValue(serialized, VaultUploadSession.class));
        } catch (JsonProcessingException exception) {
            return Optional.empty();
        }
    }

    public void refreshTtl(String finalObjectKey, long ttlSeconds) {
        if (!StringUtils.hasText(finalObjectKey)) {
            return;
        }
        try {
            redisTemplate.expire(sessionKey(finalObjectKey), Duration.ofSeconds(Math.max(MIN_TTL_SECONDS, ttlSeconds)));
        } catch (RuntimeException ignored) {
        }
    }

    public void delete(String finalObjectKey) {
        if (!StringUtils.hasText(finalObjectKey)) {
            return;
        }
        try {
            redisTemplate.delete(sessionKey(finalObjectKey));
        } catch (RuntimeException ignored) {
        }
    }

    private String sessionKey(String finalObjectKey) {
        return KEY_PREFIX + finalObjectKey.trim();
    }

    public record VaultUploadSession(
            Long userIdx,
            String finalObjectKey,
            String encryptedSaveName,
            String uploadId,
            int keyVersion,
            String wrappedDek,
            String noncePrefixBase64,
            int chunkSize,
            long plaintextSize,
            long encryptedFileSize,
            int partitionCount,
            boolean partitioned
    ) {
    }
}
