package com.example.WaffleBear.file.upload;

import com.example.WaffleBear.administrator.StorageAnalyticsService;
import com.example.WaffleBear.common.exception.BaseException;
import com.example.WaffleBear.file.FileUpDownloadRepository;
import com.example.WaffleBear.file.crypto.VaultChunkCrypto;
import com.example.WaffleBear.file.crypto.VaultFileCryptoService;
import com.example.WaffleBear.file.model.FileNodeType;
import com.example.WaffleBear.file.service.StoragePlanService;
import com.example.WaffleBear.file.upload.dto.UploadDto;
import com.example.WaffleBear.file.version.FileVersionLifecycleService;
import com.example.WaffleBear.file.version.FileVersionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VaultStreamingUploadServiceTest {

    @Mock
    private FileUpDownloadRepository fileUpDownloadRepository;

    @Mock
    private UploadObjectStorageService uploadObjectStorageService;

    @Mock
    private StoragePlanService storagePlanService;

    @Mock
    private UploadFolderService uploadFolderService;

    @Mock
    private StorageAnalyticsService storageAnalyticsService;

    @Mock
    private UploadReservationStore uploadReservationStore;

    @Mock
    private FileVersionService fileVersionService;

    @Mock
    private FileVersionLifecycleService fileVersionLifecycleService;

    @Mock
    private TransactionTemplate transactionTemplate;

    @Mock
    private VaultFileCryptoService vaultFileCryptoService;

    @Mock
    private VaultUploadSessionStore vaultUploadSessionStore;

    @InjectMocks
    private UploadService uploadService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(uploadService, "vaultFileCryptoService", vaultFileCryptoService);
        ReflectionTestUtils.setField(uploadService, "vaultUploadSessionStore", vaultUploadSessionStore);
        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(new SimpleTransactionStatus());
        });
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void vaultInitPreparesStreamingSessionsAndCleansUpOnQuotaFailure() {
        Long userIdx = 7L;
        long largeSize = 150L * 1024 * 1024;
        long encSize = VaultChunkCrypto.encryptedSize(largeSize, VaultChunkCrypto.DEFAULT_CHUNK_SIZE);
        String encKey = "7/vault/stream-uuid.enc";

        when(storagePlanService.resolveQuota(userIdx)).thenReturn(new StoragePlanService.StorageQuota(
                "ADMIN", "Admin", "Admin", 1_000_000_000L, 0L, 1_000_000_000L, true, true, 1_000_000_000L, 500
        ));
        when(uploadFolderService.isVaultUploadDestination(eq(userIdx), any(UploadDto.InitReq.class))).thenReturn(true);
        when(vaultFileCryptoService.supportsStreamingPartEncryption(80L * 1024 * 1024)).thenReturn(true);
        when(vaultFileCryptoService.prepareStreamingEncryption(userIdx, largeSize))
                .thenReturn(new VaultFileCryptoService.PreparedVaultEncryption(
                        encKey, "stream-uuid.enc", 1, "wrapped-dek", "nonce-b64",
                        VaultChunkCrypto.DEFAULT_CHUNK_SIZE, largeSize, encSize
                ));
        when(uploadObjectStorageService.initiateMultipartUpload(encKey, "application/octet-stream"))
                .thenReturn("mp-vault-1");
        when(uploadObjectStorageService.getPresignedUrlExpirySeconds()).thenReturn(1800);
        when(fileUpDownloadRepository.sumStoredFileBytesByUser(userIdx, FileNodeType.FILE)).thenReturn(0L);
        when(fileVersionLifecycleService.sumStoredVersionBytes(userIdx)).thenReturn(0L);
        when(uploadReservationStore.reserve(eq(userIdx), eq(1_000_000_000L), eq(0L), any(), anyLong())).thenReturn(true);

        UploadDto.InitReq req = UploadDto.InitReq.builder()
                .fileOriginName("secret-video.mp4")
                .fileFormat("mp4")
                .fileSize(largeSize)
                .contentType("video/mp4")
                .vaultMode(true)
                .spaceType("VAULT")
                .build();

        List<UploadDto.ChunkRes> responses = uploadService.init(userIdx, List.of(req));

        assertThat(responses).hasSize(2);
        assertThat(responses).allSatisfy(chunk -> {
            assertThat(chunk.getVaultStreaming()).isTrue();
            assertThat(chunk.getFinalObjectKey()).isEqualTo(encKey);
            assertThat(chunk.getPresignedUploadUrl()).startsWith("/file/upload/vault-part?objectKey=");
        });
        verify(vaultUploadSessionStore).save(any(VaultUploadSessionStore.VaultUploadSession.class), eq(2100L));

        when(uploadReservationStore.reserve(eq(userIdx), eq(1_000_000_000L), eq(0L), any(), anyLong())).thenReturn(false);
        assertThatThrownBy(() -> uploadService.init(userIdx, List.of(req)))
                .isInstanceOf(BaseException.class);
        verify(uploadObjectStorageService).abortMultipartUpload(encKey, "mp-vault-1");
        verify(vaultUploadSessionStore).delete(encKey);
    }

    @Test
    void uploadEncryptedVaultPartValidatesRefreshesAndStreamsToStorage() {
        Long userIdx = 7L;
        String encKey = "7/vault/part-test.enc";
        int partPlainSize = VaultChunkCrypto.DEFAULT_CHUNK_SIZE;
        long totalPlainSize = 80L * 1024 * 1024 + partPlainSize;
        VaultUploadSessionStore.VaultUploadSession session = new VaultUploadSessionStore.VaultUploadSession(
                userIdx, encKey, "part-test.enc", "mp-vault-2", 1, "wrapped", "nonce",
                VaultChunkCrypto.DEFAULT_CHUNK_SIZE, totalPlainSize,
                VaultChunkCrypto.encryptedSize(totalPlainSize, VaultChunkCrypto.DEFAULT_CHUNK_SIZE),
                2, true
        );
        when(vaultUploadSessionStore.find(encKey)).thenReturn(Optional.of(session));
        when(uploadObjectStorageService.getPresignedUrlExpirySeconds()).thenReturn(1800);
        when(vaultFileCryptoService.unwrapStreamMaterial("wrapped", 1, "nonce", VaultChunkCrypto.DEFAULT_CHUNK_SIZE))
                .thenReturn(new VaultFileCryptoService.StreamCryptoMaterial(
                        new byte[VaultChunkCrypto.AES_KEY_BYTES],
                        new byte[VaultChunkCrypto.NONCE_PREFIX_BYTES],
                        VaultChunkCrypto.DEFAULT_CHUNK_SIZE
                ));
        when(uploadObjectStorageService.uploadEncryptedStreamPart(
                eq(encKey), eq("mp-vault-2"), eq(2), any(),
                eq(VaultChunkCrypto.encryptedPartSize(partPlainSize, VaultChunkCrypto.DEFAULT_CHUNK_SIZE, true))
        )).thenReturn("\"vault-part-2-etag\"");

        UploadDto.VaultPartRes res = uploadService.uploadEncryptedVaultPart(
                userIdx,
                encKey,
                2,
                new ByteArrayInputStream(new byte[partPlainSize]),
                partPlainSize
        );

        assertThat(res.getPartNumber()).isEqualTo(2);
        assertThat(res.getETag()).isEqualTo("\"vault-part-2-etag\"");
        verify(vaultUploadSessionStore).refreshTtl(encKey, 2100L);
    }

    @Test
    void completeVaultStreamingFinalizesWithoutReEncryptingOrDeletingEncryptedObject() {
        Long userIdx = 7L;
        String encKey = "7/vault/stream-done.enc";
        long plainSize = 150_000_000L;
        long encSize = VaultChunkCrypto.encryptedSize(plainSize, VaultChunkCrypto.DEFAULT_CHUNK_SIZE);
        VaultUploadSessionStore.VaultUploadSession session = new VaultUploadSessionStore.VaultUploadSession(
                userIdx, encKey, "stream-done.enc", "mp-vault-done", 1, "wrapped", "nonce",
                VaultChunkCrypto.DEFAULT_CHUNK_SIZE, plainSize, encSize, 2, true
        );
        List<UploadDto.CompletedPart> parts = List.of(
                UploadDto.CompletedPart.builder().partNumber(1).eTag("\"e1\"").build(),
                UploadDto.CompletedPart.builder().partNumber(2).eTag("\"e2\"").build()
        );
        UploadDto.CompleteReq req = UploadDto.CompleteReq.builder()
                .fileOriginName("vault-movie.mp4")
                .fileFormat("mp4")
                .fileSize(plainSize)
                .finalObjectKey(encKey)
                .uploadId("mp-vault-done")
                .parts(parts)
                .chunkObjectKeys(List.of())
                .vaultMode(true)
                .spaceType("VAULT")
                .build();

        when(fileUpDownloadRepository.findByUser_IdxAndFileSavePath(userIdx, encKey)).thenReturn(Optional.empty());
        when(uploadFolderService.isVaultUploadDestination(userIdx, req)).thenReturn(true);
        when(vaultUploadSessionStore.find(encKey)).thenReturn(Optional.of(session));
        when(uploadObjectStorageService.objectExists(encKey)).thenReturn(false);
        when(uploadObjectStorageService.getObjectSize(encKey)).thenReturn(encSize);
        when(storagePlanService.resolveQuota(userIdx)).thenReturn(new StoragePlanService.StorageQuota(
                "ADMIN", "Admin", "Admin", 1_000_000_000L, 0L, 1_000_000_000L, true, true, 1_000_000_000L, 500
        ));
        when(uploadReservationStore.reservedBytes(userIdx, encKey)).thenReturn(0L);

        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        UploadDto.CompleteRes res = uploadService.complete(userIdx, req);

        assertThat(res.getFinalObjectKey()).isEqualTo(encKey);
        assertThat(res.getFileSaveName()).isEqualTo("stream-done.enc");
        verify(uploadObjectStorageService).completeMultipartUpload(encKey, "mp-vault-done", parts);
        verify(vaultFileCryptoService, never()).encryptPlaintextObject(anyLong(), any(), anyLong());
        verify(uploadFolderService).saveCompletedUpload(
                eq(userIdx), eq(req), eq("vault-movie.mp4"), eq("mp4"), eq(plainSize), eq(encKey), any()
        );
        verify(vaultUploadSessionStore).delete(encKey);

        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCommit();
        }
        verify(uploadObjectStorageService, never()).deleteObjectKeys(any());
    }

    @Test
    void completeVaultObjectFailsCleanlyWhenSessionExpiredOrSizeMismatched() {
        Long userIdx = 7L;
        String encKey = "7/vault/expired.enc";
        UploadDto.CompleteReq req = UploadDto.CompleteReq.builder()
                .fileOriginName("vault-movie.mp4")
                .fileFormat("mp4")
                .fileSize(150_000_000L)
                .finalObjectKey(encKey)
                .uploadId("mp-vault-expired")
                .parts(List.of())
                .chunkObjectKeys(List.of())
                .vaultMode(true)
                .spaceType("VAULT")
                .build();

        when(fileUpDownloadRepository.findByUser_IdxAndFileSavePath(userIdx, encKey)).thenReturn(Optional.empty());
        when(uploadFolderService.isVaultUploadDestination(userIdx, req)).thenReturn(true);
        when(vaultUploadSessionStore.find(encKey)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> uploadService.complete(userIdx, req))
                .isInstanceOf(BaseException.class);

        verify(uploadObjectStorageService).abortMultipartUpload(encKey, "mp-vault-expired");
        verify(uploadObjectStorageService).deleteObjectKeys(List.of(encKey));
        verify(vaultFileCryptoService, never()).encryptPlaintextObject(anyLong(), any(), anyLong());
        verify(uploadReservationStore).release(encKey);
    }

    @Test
    void abortDeletesVaultUploadSessionWhenPresent() {
        Long userIdx = 7L;
        String encKey = "7/vault/aborted.enc";
        UploadDto.AbortReq req = UploadDto.AbortReq.builder()
                .finalObjectKey(encKey)
                .uploadId("mp-vault-abort")
                .chunkObjectKeys(List.of())
                .build();

        when(fileUpDownloadRepository.findByUser_IdxAndFileSavePath(userIdx, encKey)).thenReturn(Optional.empty());
        uploadService.abort(userIdx, req);

        verify(vaultUploadSessionStore).delete(encKey);
    }
}
