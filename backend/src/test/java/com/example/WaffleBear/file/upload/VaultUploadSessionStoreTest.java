package com.example.WaffleBear.file.upload;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VaultUploadSessionStoreTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private VaultUploadSessionStore store;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        store = new VaultUploadSessionStore(redisTemplate, new ObjectMapper());
    }

    @Test
    void saveFindRefreshAndDeleteRoundTrip() {
        VaultUploadSessionStore.VaultUploadSession session = new VaultUploadSessionStore.VaultUploadSession(
                7L,
                "7/vault/encrypted-id.enc",
                "encrypted-id.enc",
                "mp-vault-1",
                1,
                "wrapped-dek-b64",
                "nonce-prefix-b64",
                1048576,
                160_000_000L,
                160_002_448L,
                2,
                true
        );

        StringBuilder savedJson = new StringBuilder();
        org.mockito.Mockito.doAnswer(invocation -> {
            savedJson.setLength(0);
            savedJson.append((String) invocation.getArgument(1));
            return null;
        }).when(valueOperations).set(
                eq("fileinnout:upload:vault-session:7/vault/encrypted-id.enc"),
                any(String.class),
                eq(Duration.ofSeconds(1800))
        );

        store.save(session, 1800L);

        when(valueOperations.get("fileinnout:upload:vault-session:7/vault/encrypted-id.enc"))
                .thenReturn(savedJson.toString());

        Optional<VaultUploadSessionStore.VaultUploadSession> loaded = store.find("7/vault/encrypted-id.enc");
        assertThat(loaded).contains(session);

        store.refreshTtl("7/vault/encrypted-id.enc", 900L);
        verify(redisTemplate).expire(
                "fileinnout:upload:vault-session:7/vault/encrypted-id.enc",
                Duration.ofSeconds(900)
        );

        store.delete("7/vault/encrypted-id.enc");
        verify(redisTemplate).delete("fileinnout:upload:vault-session:7/vault/encrypted-id.enc");
    }
}
