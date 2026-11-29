package com.example.WaffleBear.file.upload;

import com.example.WaffleBear.administrator.StorageAnalyticsService;
import com.example.WaffleBear.common.exception.BaseException;
import com.example.WaffleBear.common.model.BaseResponseStatus;
import com.example.WaffleBear.file.FileUpDownloadRepository;
import com.example.WaffleBear.file.model.FileInfo;
import com.example.WaffleBear.file.model.FileNodeType;
import com.example.WaffleBear.file.service.StoragePlanService;
import com.example.WaffleBear.file.upload.dto.UploadDto;
import com.example.WaffleBear.file.version.FileVersionLifecycleService;
import com.example.WaffleBear.file.version.FileVersionService;
import com.example.WaffleBear.user.model.User;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UploadServiceTest {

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

    @InjectMocks
    private UploadService uploadService;

    @BeforeEach
    void runTransactionTemplateCallbacks() {
        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(new SimpleTransactionStatus());
        });
    }
    @AfterEach
    void clearTransactionSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void completeIsNotTransactionalBecauseStorageVerificationRunsOutsideDbBoundary() throws Exception {
        assertThat(UploadService.class
                .getMethod("complete", Long.class, UploadDto.CompleteReq.class)
                .isAnnotationPresent(Transactional.class))
                .isFalse();
    }
    @Test
    void completeDeletesUploadedObjectsAndReleasesReservationWhenPreSaveValidationFails() throws Exception {
        Long userIdx = 7L;
        String finalObjectKey = "7/final.bin";
        List<String> chunkObjectKeys = List.of("7/tmp/upload.part00001of00002.bin", "7/tmp/upload.part00002of00002.bin");
        UploadDto.CompleteReq request = UploadDto.CompleteReq.builder()
                .fileOriginName("large.bin")
                .fileFormat("bin")
                .fileSize(200L)
                .finalObjectKey(finalObjectKey)
                .chunkObjectKeys(chunkObjectKeys)
                .build();

        when(fileUpDownloadRepository.findByUser_IdxAndFileSavePath(userIdx, finalObjectKey))
                .thenReturn(Optional.empty());
        when(uploadObjectStorageService.resolveCompletedObjectSize(finalObjectKey, 200L)).thenReturn(200L);
        when(storagePlanService.resolveQuota(userIdx)).thenReturn(new StoragePlanService.StorageQuota(
                "FREE",
                "Free",
                "Free",
                100L,
                0L,
                100L,
                false,
                false,
                1_000L,
                10
        ));
        when(uploadReservationStore.reservedBytes(userIdx, finalObjectKey)).thenReturn(0L);

        assertThatThrownBy(() -> uploadService.complete(userIdx, request))
                .isInstanceOf(BaseException.class);

        verify(uploadFolderService, never()).saveCompletedUpload(any(), any(), any(), any(), any(Long.class), any());
        verify(uploadObjectStorageService, times(2)).deleteObjectKeys(any());
        verify(uploadReservationStore).release(finalObjectKey);
        verify(storageAnalyticsService, never()).recordIngress(any(), any(), any(), any(Long.class), any(), any());
    }

    @Test
    void completeIgnoresAnalyticsFailureAfterFileSave() throws Exception {
        Long userIdx = 7L;
        String finalObjectKey = "7/final.bin";
        UploadDto.CompleteReq request = UploadDto.CompleteReq.builder()
                .fileOriginName("ok.bin")
                .fileFormat("bin")
                .fileSize(128L)
                .finalObjectKey(finalObjectKey)
                .chunkObjectKeys(List.of())
                .build();

        when(fileUpDownloadRepository.findByUser_IdxAndFileSavePath(userIdx, finalObjectKey))
                .thenReturn(Optional.empty());
        when(uploadObjectStorageService.resolveCompletedObjectSize(finalObjectKey, 128L)).thenReturn(128L);
        when(storagePlanService.resolveQuota(userIdx)).thenReturn(new StoragePlanService.StorageQuota(
                "FREE",
                "Free",
                "Free",
                1_000L,
                0L,
                1_000L,
                false,
                false,
                1_000L,
                10
        ));
        when(uploadReservationStore.reservedBytes(userIdx, finalObjectKey)).thenReturn(0L);
        doThrow(new RuntimeException("ledger down"))
                .when(storageAnalyticsService)
                .recordIngress(any(), any(), any(), anyLong(), any(), any());

        UploadDto.CompleteRes result = uploadService.complete(userIdx, request);

        assertThat(result.getFinalObjectKey()).isEqualTo(finalObjectKey);
        verify(uploadFolderService).saveCompletedUpload(eq(userIdx), eq(request), eq("ok.bin"), eq("bin"), eq(128L), eq(finalObjectKey));
        verify(uploadReservationStore).release(finalObjectKey);
        verify(uploadObjectStorageService, never()).deleteObjectKeys(any());
    }

    @Test
    void completeReplaceSubtractsPreviousSizeAndDeletesOldObjectAfterSave() throws Exception {
        Long userIdx = 7L;
        Long replaceFileId = 22L;
        String oldObjectKey = "7/old.bin";
        String finalObjectKey = "7/new.bin";
        UploadDto.CompleteReq request = UploadDto.CompleteReq.builder()
                .fileOriginName("new.bin")
                .fileFormat("bin")
                .fileSize(300L)
                .finalObjectKey(finalObjectKey)
                .chunkObjectKeys(List.of())
                .replaceFileId(replaceFileId)
                .build();
        FileInfo replaceTarget = FileInfo.builder()
                .idx(replaceFileId)
                .user(User.builder().idx(userIdx).build())
                .nodeType(FileNodeType.FILE)
                .fileOriginName("old.bin")
                .fileFormat("bin")
                .fileSaveName("old.bin")
                .fileSavePath(oldObjectKey)
                .fileSize(250L)
                .lockedFile(false)
                .trashed(false)
                .build();

        when(fileUpDownloadRepository.findByIdxAndUser_Idx(replaceFileId, userIdx))
                .thenReturn(Optional.of(replaceTarget));
        when(fileUpDownloadRepository.findByUser_IdxAndFileSavePath(userIdx, finalObjectKey))
                .thenReturn(Optional.empty());
        when(fileUpDownloadRepository.sumStoredFileBytesByUser(userIdx, FileNodeType.FILE))
                .thenReturn(900L);
        when(uploadObjectStorageService.resolveCompletedObjectSize(finalObjectKey, 300L)).thenReturn(300L);
        when(storagePlanService.resolveQuota(userIdx)).thenReturn(new StoragePlanService.StorageQuota(
                "FREE",
                "Free",
                "Free",
                1_000L,
                0L,
                1_000L,
                false,
                false,
                1_000L,
                10
        ));
        when(uploadReservationStore.reservedBytes(userIdx, finalObjectKey)).thenReturn(0L);

        UploadDto.CompleteRes result = uploadService.complete(userIdx, request);

        assertThat(result.getFinalObjectKey()).isEqualTo(finalObjectKey);
        verify(fileVersionService).snapshotCurrent(replaceTarget);
        verify(uploadFolderService).saveCompletedUpload(eq(userIdx), eq(request), eq("new.bin"), eq("bin"), eq(300L), eq(finalObjectKey));
        verify(uploadObjectStorageService).deleteObjectKeys(any());
    }

    @Test
    void completeDeletesFinalAndChunksWhenTransactionRollsBackAfterSave() throws Exception {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        Long userIdx = 7L;
        String finalObjectKey = "7/final.bin";
        List<String> chunkObjectKeys = List.of("7/tmp/upload.part00001of00002.bin", "7/tmp/upload.part00002of00002.bin");
        UploadDto.CompleteReq request = UploadDto.CompleteReq.builder()
                .fileOriginName("ok.bin")
                .fileFormat("bin")
                .fileSize(128L)
                .finalObjectKey(finalObjectKey)
                .chunkObjectKeys(chunkObjectKeys)
                .build();

        when(fileUpDownloadRepository.findByUser_IdxAndFileSavePath(userIdx, finalObjectKey))
                .thenReturn(Optional.empty());
        when(uploadObjectStorageService.resolveCompletedObjectSize(finalObjectKey, 128L)).thenReturn(128L);
        when(storagePlanService.resolveQuota(userIdx)).thenReturn(new StoragePlanService.StorageQuota(
                "FREE",
                "Free",
                "Free",
                1_000L,
                0L,
                1_000L,
                false,
                false,
                1_000L,
                10
        ));
        when(uploadReservationStore.reservedBytes(userIdx, finalObjectKey)).thenReturn(0L);

        UploadDto.CompleteRes result = uploadService.complete(userIdx, request);

        assertThat(result.getFinalObjectKey()).isEqualTo(finalObjectKey);
        verify(uploadFolderService).saveCompletedUpload(eq(userIdx), eq(request), eq("ok.bin"), eq("bin"), eq(128L), eq(finalObjectKey));
        verify(uploadObjectStorageService, never()).deleteObjectKeys(any());

        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        }

        verify(uploadObjectStorageService, times(2)).deleteObjectKeys(any());
    }

    @Test
    void completeDeletesChunksAndReplacedObjectOnlyAfterTransactionCommit() throws Exception {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        Long userIdx = 7L;
        Long replaceFileId = 22L;
        String oldObjectKey = "7/old.bin";
        String finalObjectKey = "7/new.bin";
        List<String> chunkObjectKeys = List.of("7/tmp/upload.part00001of00001.bin");
        UploadDto.CompleteReq request = UploadDto.CompleteReq.builder()
                .fileOriginName("new.bin")
                .fileFormat("bin")
                .fileSize(300L)
                .finalObjectKey(finalObjectKey)
                .chunkObjectKeys(chunkObjectKeys)
                .replaceFileId(replaceFileId)
                .build();
        FileInfo replaceTarget = FileInfo.builder()
                .idx(replaceFileId)
                .user(User.builder().idx(userIdx).build())
                .nodeType(FileNodeType.FILE)
                .fileOriginName("old.bin")
                .fileFormat("bin")
                .fileSaveName("old.bin")
                .fileSavePath(oldObjectKey)
                .fileSize(250L)
                .lockedFile(false)
                .trashed(false)
                .build();

        when(fileUpDownloadRepository.findByIdxAndUser_Idx(replaceFileId, userIdx))
                .thenReturn(Optional.of(replaceTarget));
        when(fileUpDownloadRepository.findByUser_IdxAndFileSavePath(userIdx, finalObjectKey))
                .thenReturn(Optional.empty());
        when(fileUpDownloadRepository.sumStoredFileBytesByUser(userIdx, FileNodeType.FILE))
                .thenReturn(900L);
        when(uploadObjectStorageService.resolveCompletedObjectSize(finalObjectKey, 300L)).thenReturn(300L);
        when(storagePlanService.resolveQuota(userIdx)).thenReturn(new StoragePlanService.StorageQuota(
                "FREE",
                "Free",
                "Free",
                1_000L,
                0L,
                1_000L,
                false,
                false,
                1_000L,
                10
        ));
        when(uploadReservationStore.reservedBytes(userIdx, finalObjectKey)).thenReturn(0L);

        UploadDto.CompleteRes result = uploadService.complete(userIdx, request);

        assertThat(result.getFinalObjectKey()).isEqualTo(finalObjectKey);
        verify(fileVersionService).snapshotCurrent(replaceTarget);
        verify(uploadFolderService).saveCompletedUpload(eq(userIdx), eq(request), eq("new.bin"), eq("bin"), eq(300L), eq(finalObjectKey));
        verify(uploadObjectStorageService, never()).deleteObjectKeys(any());

        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCommit();
        }

        verify(uploadObjectStorageService, times(2)).deleteObjectKeys(any());
    }

    @Test
    void abortIsNotTransactionalBecauseObjectCleanupRunsOutsideDbBoundary() throws Exception {
        assertThat(UploadService.class
                .getMethod("abort", Long.class, UploadDto.AbortReq.class)
                .isAnnotationPresent(Transactional.class))
                .isFalse();
    }

    @Test
    void abortCleansObjectsAndReservationWhenAnalyticsFails() throws Exception {
        Long userIdx = 7L;
        String finalObjectKey = "7/final.bin";
        List<String> chunkObjectKeys = List.of("7/tmp/upload.part00001of00002.bin", "7/tmp/upload.part00002of00002.bin");
        UploadDto.AbortReq request = UploadDto.AbortReq.builder()
                .finalObjectKey(finalObjectKey)
                .chunkObjectKeys(chunkObjectKeys)
                .build();

        when(fileUpDownloadRepository.findByUser_IdxAndFileSavePath(userIdx, finalObjectKey))
                .thenReturn(Optional.empty());
        when(uploadObjectStorageService.sumExistingObjectSizes(any())).thenReturn(64L);
        doThrow(new RuntimeException("ledger down"))
                .when(storageAnalyticsService)
                .recordIngress(any(), any(), any(), anyLong(), any(), any());

        UploadDto.ActionRes result = uploadService.abort(userIdx, request);

        assertThat(result.getAction()).isEqualTo("abort-upload");
        assertThat(result.getAffectedCount()).isEqualTo(3);
        verify(uploadObjectStorageService).deleteObjectKeys(any());
        verify(uploadReservationStore).release(finalObjectKey);
    }

    @Test
    void initAllowsEllipsisNamesAndUpTo255CharFileNames() throws Exception {
        Long userIdx = 7L;
        String name255 = "v".repeat(251) + ".mp4";
        when(storagePlanService.resolveQuota(userIdx)).thenReturn(new StoragePlanService.StorageQuota(
                "ADMIN",
                "Admin",
                "Admin",
                10_000_000L,
                0L,
                10_000_000L,
                true,
                true,
                1_000_000L,
                500
        ));
        when(uploadObjectStorageService.generatePresignedUploadUrl(any())).thenReturn("http://minio.local/put");
        when(uploadObjectStorageService.getPresignedUrlExpirySeconds()).thenReturn(1800);
        when(fileUpDownloadRepository.sumStoredFileBytesByUser(userIdx, FileNodeType.FILE)).thenReturn(0L);
        when(fileVersionLifecycleService.sumStoredVersionBytes(userIdx)).thenReturn(0L);
        when(uploadReservationStore.reserve(eq(userIdx), eq(10_000_000L), eq(0L), any(), anyLong())).thenReturn(true);

        List<UploadDto.InitReq> requests = List.of(
                UploadDto.InitReq.builder()
                        .fileOriginName("여행 영상...최종..컷.mp4")
                        .fileFormat("mp4")
                        .fileSize(128L)
                        .relativePath("여행...2026/여행 영상...최종..컷.mp4")
                        .build(),
                UploadDto.InitReq.builder()
                        .fileOriginName(name255)
                        .fileFormat("mp4")
                        .fileSize(256L)
                        .relativePath(name255)
                        .build()
        );

        List<UploadDto.ChunkRes> responses = uploadService.init(userIdx, requests);

        assertThat(responses).hasSize(2);
        assertThat(responses.get(0).getFileOriginName()).isEqualTo("여행 영상...최종..컷.mp4");
        assertThat(responses.get(1).getFileOriginName()).hasSize(255);
        verify(uploadFolderService).ensureFolderHierarchies(userIdx, requests);
    }

    @Test
    void initRejectsTraversalSegmentsAndOver255CharFileNamesWithDetailMessage() {
        Long userIdx = 7L;
        when(storagePlanService.resolveQuota(userIdx)).thenReturn(new StoragePlanService.StorageQuota(
                "ADMIN",
                "Admin",
                "Admin",
                10_000_000L,
                0L,
                10_000_000L,
                true,
                true,
                1_000_000L,
                500
        ));

        for (String invalidName : new String[]{".", "..", "bad/clip.mp4", "bad\\clip.mp4", "bad\u0000.mp4"}) {
            UploadDto.InitReq badReq = UploadDto.InitReq.builder()
                    .fileOriginName(invalidName)
                    .fileFormat("mp4")
                    .fileSize(10L)
                    .build();
            assertThatThrownBy(() -> uploadService.init(userIdx, List.of(badReq)))
                    .isInstanceOfSatisfying(BaseException.class, ex -> {
                        assertThat(ex.getStatus()).isEqualTo(BaseResponseStatus.FILE_NAME_WRONG);
                        assertThat(ex.resolveMessage()).contains("파일 이름이 올바르지 않습니다");
                    });
        }

        String name256 = "a".repeat(252) + ".mp4";
        UploadDto.InitReq longReq = UploadDto.InitReq.builder()
                .fileOriginName(name256)
                .fileFormat("mp4")
                .fileSize(10L)
                .build();
        assertThatThrownBy(() -> uploadService.init(userIdx, List.of(longReq)))
                .isInstanceOfSatisfying(BaseException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(BaseResponseStatus.FILE_NAME_LENGTH_WRONG);
                    assertThat(ex.resolveMessage()).contains("255자");
                });
    }

    @Test
    void initLargeFileUsesNativeMultipartAndAbortsOnQuotaReservationFailure() {
        Long userIdx = 7L;
        long largeSize = 150L * 1024 * 1024;
        when(storagePlanService.resolveQuota(userIdx)).thenReturn(new StoragePlanService.StorageQuota(
                "ADMIN",
                "Admin",
                "Admin",
                1_000_000_000L,
                0L,
                1_000_000_000L,
                true,
                true,
                1_000_000_000L,
                500
        ));
        when(uploadObjectStorageService.initiateMultipartUpload(any(), eq("video/mp4"))).thenReturn("mp-upload-1");
        when(uploadObjectStorageService.generatePresignedPartUploadUrl(any(), eq("mp-upload-1"), eq(1)))
                .thenReturn("http://minio.local/put?uploadId=mp-upload-1&partNumber=1");
        when(uploadObjectStorageService.generatePresignedPartUploadUrl(any(), eq("mp-upload-1"), eq(2)))
                .thenReturn("http://minio.local/put?uploadId=mp-upload-1&partNumber=2");
        when(uploadObjectStorageService.getPresignedUrlExpirySeconds()).thenReturn(1800);
        when(fileUpDownloadRepository.sumStoredFileBytesByUser(userIdx, FileNodeType.FILE)).thenReturn(0L);
        when(fileVersionLifecycleService.sumStoredVersionBytes(userIdx)).thenReturn(0L);
        when(uploadReservationStore.reserve(eq(userIdx), eq(1_000_000_000L), eq(0L), any(), anyLong())).thenReturn(true);

        UploadDto.InitReq largeReq = UploadDto.InitReq.builder()
                .fileOriginName("movie.mp4")
                .fileFormat("mp4")
                .fileSize(largeSize)
                .contentType("video/mp4")
                .build();

        List<UploadDto.ChunkRes> responses = uploadService.init(userIdx, List.of(largeReq));

        assertThat(responses).hasSize(2);
        assertThat(responses.get(0).getUploadId()).isEqualTo("mp-upload-1");
        assertThat(responses.get(0).getPartNumber()).isEqualTo(1);
        assertThat(responses.get(1).getUploadId()).isEqualTo("mp-upload-1");
        assertThat(responses.get(1).getPartNumber()).isEqualTo(2);
        assertThat(responses.get(0).getObjectKey()).isEqualTo(responses.get(0).getFinalObjectKey());

        when(uploadReservationStore.reserve(eq(userIdx), eq(1_000_000_000L), eq(0L), any(), anyLong())).thenReturn(false);
        assertThatThrownBy(() -> uploadService.init(userIdx, List.of(largeReq)))
                .isInstanceOf(BaseException.class);
        verify(uploadObjectStorageService).abortMultipartUpload(any(), eq("mp-upload-1"));
    }

    @Test
    void completeWithUploadIdCompletesMultipartWithoutComposeOrTempDelete() {
        Long userIdx = 7L;
        String finalObjectKey = "7/movie.mp4";
        List<UploadDto.CompletedPart> parts = List.of(
                UploadDto.CompletedPart.builder().partNumber(1).eTag("\"e1\"").build(),
                UploadDto.CompletedPart.builder().partNumber(2).eTag("\"e2\"").build()
        );
        UploadDto.CompleteReq request = UploadDto.CompleteReq.builder()
                .fileOriginName("movie.mp4")
                .fileFormat("mp4")
                .fileSize(150_000_000L)
                .finalObjectKey(finalObjectKey)
                .uploadId("mp-upload-2")
                .parts(parts)
                .chunkObjectKeys(List.of())
                .build();

        when(fileUpDownloadRepository.findByUser_IdxAndFileSavePath(userIdx, finalObjectKey))
                .thenReturn(Optional.empty());
        when(uploadObjectStorageService.objectExists(finalObjectKey)).thenReturn(false);
        when(uploadObjectStorageService.resolveCompletedObjectSize(finalObjectKey, 150_000_000L))
                .thenReturn(150_000_000L);
        when(storagePlanService.resolveQuota(userIdx)).thenReturn(new StoragePlanService.StorageQuota(
                "ADMIN",
                "Admin",
                "Admin",
                1_000_000_000L,
                0L,
                1_000_000_000L,
                true,
                true,
                1_000_000_000L,
                500
        ));
        when(uploadReservationStore.reservedBytes(userIdx, finalObjectKey)).thenReturn(0L);

        UploadDto.CompleteRes result = uploadService.complete(userIdx, request);

        assertThat(result.getFinalObjectKey()).isEqualTo(finalObjectKey);
        verify(uploadObjectStorageService).completeMultipartUpload(finalObjectKey, "mp-upload-2", parts);
        verify(uploadObjectStorageService, never()).composeFinalObject(any(), any());
        verify(uploadObjectStorageService, never()).ensureAllUploaded(any());
        verify(uploadObjectStorageService, never()).deleteObjectKeys(any());
        verify(uploadFolderService).saveCompletedUpload(eq(userIdx), eq(request), eq("movie.mp4"), eq("mp4"), eq(150_000_000L), eq(finalObjectKey));
        verify(uploadReservationStore).release(finalObjectKey);
    }

    @Test
    void completeWithUploadIdAbortsMultipartUploadWhenQuotaExceeded() {
        Long userIdx = 7L;
        String finalObjectKey = "7/movie.mp4";
        List<UploadDto.CompletedPart> parts = List.of(
                UploadDto.CompletedPart.builder().partNumber(1).eTag("\"e1\"").build()
        );
        UploadDto.CompleteReq request = UploadDto.CompleteReq.builder()
                .fileOriginName("movie.mp4")
                .fileFormat("mp4")
                .fileSize(200L)
                .finalObjectKey(finalObjectKey)
                .uploadId("mp-upload-fail")
                .parts(parts)
                .chunkObjectKeys(List.of())
                .build();

        when(fileUpDownloadRepository.findByUser_IdxAndFileSavePath(userIdx, finalObjectKey))
                .thenReturn(Optional.empty());
        when(uploadObjectStorageService.objectExists(finalObjectKey)).thenReturn(false);
        when(uploadObjectStorageService.resolveCompletedObjectSize(finalObjectKey, 200L)).thenReturn(200L);
        when(storagePlanService.resolveQuota(userIdx)).thenReturn(new StoragePlanService.StorageQuota(
                "FREE",
                "Free",
                "Free",
                100L,
                0L,
                100L,
                false,
                false,
                1_000L,
                10
        ));
        when(uploadReservationStore.reservedBytes(userIdx, finalObjectKey)).thenReturn(0L);

        assertThatThrownBy(() -> uploadService.complete(userIdx, request))
                .isInstanceOf(BaseException.class);

        verify(uploadObjectStorageService).abortMultipartUpload(finalObjectKey, "mp-upload-fail");
        verify(uploadObjectStorageService, times(1)).deleteObjectKeys(eq(List.of(finalObjectKey)));
        verify(uploadReservationStore).release(finalObjectKey);
    }

    @Test
    void abortWithUploadIdRecordsUploadedBytesAndAbortsMultipartSession() {
        Long userIdx = 7L;
        String finalObjectKey = "7/movie.mp4";
        UploadDto.AbortReq request = UploadDto.AbortReq.builder()
                .finalObjectKey(finalObjectKey)
                .uploadId("mp-upload-abort")
                .chunkObjectKeys(List.of())
                .build();

        when(fileUpDownloadRepository.findByUser_IdxAndFileSavePath(userIdx, finalObjectKey))
                .thenReturn(Optional.empty());
        when(uploadObjectStorageService.sumMultipartUploadedBytes(finalObjectKey, "mp-upload-abort"))
                .thenReturn(80_000_000L);

        UploadDto.ActionRes result = uploadService.abort(userIdx, request);

        assertThat(result.getAction()).isEqualTo("abort-upload");
        assertThat(result.getAffectedCount()).isEqualTo(2);
        verify(uploadObjectStorageService).abortMultipartUpload(finalObjectKey, "mp-upload-abort");
        verify(uploadReservationStore).release(finalObjectKey);
    }
}
