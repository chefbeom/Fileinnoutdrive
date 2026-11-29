package com.example.WaffleBear.file.upload;

import com.example.WaffleBear.administrator.StorageAnalyticsService;
import com.example.WaffleBear.administrator.storage.DataTransferSource;
import com.example.WaffleBear.administrator.storage.DataTransferStatus;
import com.example.WaffleBear.common.exception.BaseException;
import com.example.WaffleBear.common.model.BaseResponseStatus;
import com.example.WaffleBear.file.FileUpDownloadRepository;
import com.example.WaffleBear.file.crypto.VaultChunkCrypto;
import com.example.WaffleBear.file.crypto.VaultFileCryptoService;
import com.example.WaffleBear.file.model.FileInfo;
import com.example.WaffleBear.file.model.FileNodeType;
import com.example.WaffleBear.file.service.FileThumbnailService;
import com.example.WaffleBear.file.service.StoragePlanService;
import com.example.WaffleBear.file.version.FileVersionLifecycleService;
import com.example.WaffleBear.file.version.FileVersionService;
import com.example.WaffleBear.file.upload.dto.UploadDto;
import com.example.WaffleBear.user.model.User;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class UploadService {

    private static final long PARTITION_SIZE_BYTES = 100L * 1024 * 1024;
    private static final long CHUNK_SIZE_BYTES = 80L * 1024 * 1024;
    private static final long MIN_FINAL_PARTITION_SIZE_BYTES = 10L * 1024 * 1024;
    private static final long RESERVATION_GRACE_SECONDS = 5L * 60L;
    private static final int MAX_FILE_NAME_LENGTH = 255;
    private final FileUpDownloadRepository fileUpDownloadRepository;
    private final UploadObjectStorageService uploadObjectStorageService;
    private final StoragePlanService storagePlanService;
    private final UploadFolderService uploadFolderService;
    private final StorageAnalyticsService storageAnalyticsService;
    private final UploadReservationStore uploadReservationStore;
    private final FileVersionService fileVersionService;
    private final FileVersionLifecycleService fileVersionLifecycleService;
    private final TransactionTemplate transactionTemplate;

    @Autowired(required = false)
    private VaultFileCryptoService vaultFileCryptoService;

    @Autowired(required = false)
    private VaultUploadSessionStore vaultUploadSessionStore;

    @Autowired(required = false)
    private FileThumbnailService fileThumbnailService;

    private record CompleteUploadPlan(
            Optional<FileInfo> existingFile,
            Long replaceFileId,
            String replacedObjectKey,
            long replacedBytes,
            boolean vaultDestination
    ) {
    }

    private record PendingMultipartSession(String finalObjectKey, String uploadId) {
    }

    // 해당 메서드 내에서 DB작업이 날 경우 전부 성공할 경우만 반영, 중간에 하나라도 실패시 롤백
    @Transactional
    // 맨처음 파일 저장하기 위한 작업 init이다 유저 번호, 업로드할 파일 정보들을 가지고
    public List<UploadDto.ChunkRes> init(Long userIdx, List<UploadDto.InitReq> requests) {
        // 유저 번호가 0이면 (컨트롤러에서 초기화 시켰음) 에러코드 날리고 종료
        validateUser(userIdx);

        // 만약 요청한 파일이 없거나, null일경우 에러코드 날리고 종료
        if (requests == null || requests.isEmpty()) {
            throw BaseException.from(BaseResponseStatus.FILE_EMPTY);
        }

        // 이 사용자의 저장소 요금제/플랜 정보를 조회 최대 업로드 가능 개수, 최대 파일 크기, 총 저장 용량 제한 등 확인을 위해 객채 생성
        StoragePlanService.StorageQuota storageQuota = storagePlanService.resolveQuota(userIdx);

        // 업로드하려고 하는 파일의 개수를 카운트해서, 사용자 플랜 정보에서 값을 가져와서 비교
        if (requests.size() > storageQuota.maxUploadCount()) {
            // 현재 플랜의 허용하는 파일 갯수가 초과한 경우 종료
            throw BaseException.from(BaseResponseStatus.FILE_COUNT_WRONG);
        }

        for (UploadDto.InitReq request : requests) {
            validate(request, storageQuota.maxUploadFileBytes());
        }

        uploadFolderService.ensureFolderHierarchies(userIdx, requests);

        // 업로드할 파일을 위한 리스트 생성
        List<UploadDto.ChunkRes> responses = new ArrayList<>();
        // 업로드 예정 파일들의 "용량 예약 목록"을 저장할 리스트
        List<PendingUploadReservation> pendingReservations = new ArrayList<>();
        List<PendingMultipartSession> createdMultipartSessions = new ArrayList<>();
        List<String> createdVaultSessions = new ArrayList<>();
        try {
            // 클라이언트가 보낸 파일 업로드 요청들을 하나씩 처리
            for (UploadDto.InitReq request : requests) {
                // 파일 업로드를 시작하기 위한 초기 응답을 생성, presigned URL을 생성
                long requestedSize = Math.max(0L, request.getFileSize() == null ? 0L : request.getFileSize());
                long replaceExistingSize = 0L;
                List<UploadDto.ChunkRes> initResponses = buildInitResponses(
                        userIdx,
                        request,
                        createdMultipartSessions,
                        createdVaultSessions
                );
                // 지금까지 문제가 없었으므로 해당 객체를 리스트에 저장
                responses.addAll(initResponses);

                // 업로드 초기화 응답이 정상적으로 생성된 경우에만 아래 코드를 실행
                if (!initResponses.isEmpty()) {
                    // pendingReservations는 업로드 예정 파일들의 "용량 예약 목록"
                    // PendingUploadReservation 객체를 새로 만들어서 pendingReservations 리스트에 추가
                    pendingReservations.add(new PendingUploadReservation(
                            // initResponses 리스트의 첫 번째 요소를 가져온다, getFinalObjectKey() → 최종 저장될 파일의 objectKey
                            initResponses.get(0).getFinalObjectKey(),
                            // 파일 크기를 안전하게 계산하는 코드, request.getFileSize() 가 null이면 → 0 사용 fileSize가 음수일 경우 → 최소 0으로 보정
                            Math.max(0L, requestedSize - replaceExistingSize)

                            // 이렇게 PendingUploadReservation 객체 생성 완료 그리고 pendingReservations 리스트에 추가
                    ));
                }
            }

            reservePendingUploadQuota(userIdx, storageQuota, pendingReservations);
        } catch (RuntimeException exception) {
            abortCreatedMultipartSessions(createdMultipartSessions);
            deleteCreatedVaultSessions(createdVaultSessions);
            throw exception;
        }

        return responses;
    }

    public UploadDto.VaultPartRes uploadEncryptedVaultPart(
            Long userIdx,
            String rawObjectKey,
            int partNumber,
            InputStream plainPartStream,
            long declaredContentLength
    ) {
        validateUser(userIdx);
        uploadFolderService.requireVaultUnlocked(userIdx);
        if (vaultFileCryptoService == null || vaultUploadSessionStore == null || plainPartStream == null) {
            throw BaseException.from(BaseResponseStatus.REQUEST_ERROR);
        }

        String finalObjectKey = UploadObjectRules.normalizeOwnedObjectKey(userIdx, rawObjectKey);
        VaultUploadSessionStore.VaultUploadSession session = vaultUploadSessionStore.find(finalObjectKey)
                .orElseThrow(() -> BaseException.from(
                        BaseResponseStatus.REQUEST_ERROR,
                        "비밀 공간 업로드 세션이 만료되었습니다. 다시 업로드해 주세요."
                ));

        if (!Objects.equals(session.userIdx(), userIdx)
                || partNumber < 1
                || partNumber > session.partitionCount()) {
            throw BaseException.from(BaseResponseStatus.REQUEST_ERROR);
        }

        long plainStart = (long) (partNumber - 1) * CHUNK_SIZE_BYTES;
        long plainEnd = (partNumber == session.partitionCount())
                ? session.plaintextSize()
                : Math.min(plainStart + CHUNK_SIZE_BYTES, session.plaintextSize());
        long expectedPlainPartLen = Math.max(0L, plainEnd - plainStart);
        if (declaredContentLength >= 0L && declaredContentLength != expectedPlainPartLen) {
            throw BaseException.from(BaseResponseStatus.REQUEST_ERROR);
        }

        int chunkSize = session.chunkSize();
        if (plainStart % chunkSize != 0L) {
            throw BaseException.from(BaseResponseStatus.REQUEST_ERROR);
        }
        int startChunkIndex = (int) (plainStart / chunkSize);
        boolean finalPart = (partNumber == session.partitionCount());
        long expectedEncryptedPartLen = VaultChunkCrypto.encryptedPartSize(
                expectedPlainPartLen,
                chunkSize,
                finalPart && session.plaintextSize() == 0L
        );

        long ttlSeconds = (long) uploadObjectStorageService.getPresignedUrlExpirySeconds() + RESERVATION_GRACE_SECONDS;
        vaultUploadSessionStore.refreshTtl(finalObjectKey, ttlSeconds);

        VaultFileCryptoService.StreamCryptoMaterial material = vaultFileCryptoService.unwrapStreamMaterial(
                session.wrappedDek(),
                session.keyVersion(),
                session.noncePrefixBase64(),
                chunkSize
        );

        try (InputStream encryptingStream = VaultChunkCrypto.openPartEncryptingStream(
                plainPartStream,
                expectedPlainPartLen,
                startChunkIndex,
                finalPart,
                material.dek(),
                material.noncePrefix(),
                material.chunkSize(),
                VaultChunkCrypto.STREAM_KIND_FILE
        )) {
            String eTag = uploadObjectStorageService.uploadEncryptedStreamPart(
                    finalObjectKey,
                    session.partitioned() ? session.uploadId() : null,
                    partNumber,
                    encryptingStream,
                    expectedEncryptedPartLen
            );
            return UploadDto.VaultPartRes.builder()
                    .partNumber(partNumber)
                    .eTag(eTag)
                    .build();
        } catch (BaseException exception) {
            throw exception;
        } catch (Exception exception) {
            throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
        }
    }

    public UploadDto.CompleteRes complete(Long userIdx, UploadDto.CompleteReq request) {
        validateUser(userIdx);
        validateCompleteRequest(request);

        String fileOriginName = UploadObjectRules.normalizeOriginName(request.getFileOriginName());
        String fileFormat = UploadObjectRules.normalizeFormat(request.getFileFormat(), fileOriginName);
        String finalObjectKey = UploadObjectRules.normalizeOwnedObjectKey(userIdx, request.getFinalObjectKey());
        List<String> chunkObjectKeys = UploadObjectRules.normalizeOwnedObjectKeys(userIdx, request.getChunkObjectKeys());
        String uploadId = request.getUploadId() == null ? "" : request.getUploadId().trim();
        boolean nativeMultipart = !uploadId.isBlank();
        long expectedFileSize = Math.max(0L, request.getFileSize() == null ? 0L : request.getFileSize());

        cleanupExpiredUploadReservations();

        CompleteUploadPlan uploadPlan = transactionTemplate.execute(status ->
                prepareCompleteUpload(userIdx, finalObjectKey, request.getReplaceFileId(), request)
        );
        if (uploadPlan != null && uploadPlan.existingFile().isPresent()) {
            deleteVaultUploadSessionQuietly(finalObjectKey);
            releaseUploadQuota(finalObjectKey);
            FileInfo entity = uploadPlan.existingFile().get();
            return UploadDto.CompleteRes.builder()
                    .fileOriginName(entity.getFileOriginName())
                    .fileSaveName(entity.getFileSaveName())
                    .fileFormat(entity.getFileFormat())
                    .finalObjectKey(finalObjectKey)
                    .build();
        }

        VaultUploadSessionStore.VaultUploadSession vaultSession = vaultUploadSessionStore != null
                ? vaultUploadSessionStore.find(finalObjectKey).orElse(null)
                : null;
        boolean vaultObjectPath = finalObjectKey.startsWith(userIdx + "/vault/");
        if (vaultSession != null) {
            String sessionUploadId = vaultSession.uploadId() == null ? "" : vaultSession.uploadId().trim();
            if (!Objects.equals(vaultSession.userIdx(), userIdx)
                    || uploadPlan == null
                    || !uploadPlan.vaultDestination()
                    || !Objects.equals(sessionUploadId, uploadId)) {
                cleanupFailedUpload(nativeMultipart, finalObjectKey, uploadId, chunkObjectKeys, null);
                throw BaseException.from(BaseResponseStatus.REQUEST_ERROR);
            }
        } else if (vaultObjectPath) {
            cleanupFailedUpload(nativeMultipart, finalObjectKey, uploadId, chunkObjectKeys, null);
            throw BaseException.from(
                    BaseResponseStatus.REQUEST_ERROR,
                    "비밀 공간 업로드 세션이 만료되었습니다. 다시 업로드해 주세요."
            );
        }

        if (nativeMultipart) {
            try {
                if (!uploadObjectStorageService.objectExists(finalObjectKey)) {
                    uploadObjectStorageService.completeMultipartUpload(finalObjectKey, uploadId, request.getParts());
                }
                uploadObjectStorageService.ensureUploadedObjectExists(finalObjectKey);
            } catch (RuntimeException exception) {
                cleanupFailedUpload(true, finalObjectKey, uploadId, List.of(), null);
                throw exception;
            }
        } else if (chunkObjectKeys.isEmpty()) {
            uploadObjectStorageService.ensureUploadedObjectExists(finalObjectKey);
        } else {
            uploadObjectStorageService.ensureAllUploaded(chunkObjectKeys);
            if (!uploadObjectStorageService.objectExists(finalObjectKey)) {
                uploadObjectStorageService.composeFinalObject(finalObjectKey, chunkObjectKeys);
            }
            uploadObjectStorageService.ensureUploadedObjectExists(finalObjectKey);
        }

        long actualFileSize;
        VaultFileCryptoService.VaultEncryptionResult encryptionResult = null;
        try {
            if (vaultSession != null) {
                long actualEncryptedSize = uploadObjectStorageService.getObjectSize(finalObjectKey);
                if (actualEncryptedSize != vaultSession.encryptedFileSize()) {
                    throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
                }
                actualFileSize = vaultSession.plaintextSize();
                encryptionResult = new VaultFileCryptoService.VaultEncryptionResult(
                        vaultSession.finalObjectKey(),
                        vaultSession.encryptedSaveName(),
                        vaultSession.keyVersion(),
                        vaultSession.wrappedDek(),
                        vaultSession.noncePrefixBase64(),
                        vaultSession.chunkSize(),
                        vaultSession.plaintextSize(),
                        vaultSession.encryptedFileSize()
                );
            } else {
                actualFileSize = uploadObjectStorageService.resolveCompletedObjectSize(finalObjectKey, expectedFileSize);
                if (uploadPlan != null && uploadPlan.vaultDestination() && vaultFileCryptoService != null) {
                    encryptionResult = vaultFileCryptoService.encryptPlaintextObject(userIdx, finalObjectKey, actualFileSize);
                }
            }
            final long storedFileSize = actualFileSize;
            final VaultFileCryptoService.VaultEncryptionResult finalizedEncryption = encryptionResult;
            transactionTemplate.execute(status -> {
                persistCompletedUpload(
                        userIdx,
                        request,
                        fileOriginName,
                        fileFormat,
                        storedFileSize,
                        finalObjectKey,
                        chunkObjectKeys,
                        uploadPlan,
                        finalizedEncryption
                );
                return null;
            });
        } catch (RuntimeException exception) {
            cleanupFailedUpload(nativeMultipart, finalObjectKey, uploadId, chunkObjectKeys, encryptionResult);
            throw exception;
        }
        deleteVaultUploadSessionQuietly(finalObjectKey);
        String persistedObjectKey = encryptionResult != null ? encryptionResult.encryptedObjectKey() : finalObjectKey;
        String persistedSaveName = encryptionResult != null
                ? encryptionResult.encryptedSaveName()
                : UploadObjectRules.extractFileSaveName(finalObjectKey);
        releaseUploadQuota(finalObjectKey);
        recordDriveIngressQuietly(
                userIdx,
                DataTransferStatus.COMPLETED,
                actualFileSize,
                persistedObjectKey,
                fileOriginName
        );
        if (encryptionResult != null && fileThumbnailService != null) {
            try {
                fileUpDownloadRepository.findByUser_IdxAndFileSavePath(userIdx, persistedObjectKey)
                        .ifPresent(fileThumbnailService::scheduleEncryptedThumbnailPreGeneration);
            } catch (RuntimeException ignored) {
            }
        }

        return UploadDto.CompleteRes.builder()
                .fileOriginName(fileOriginName)
                .fileSaveName(persistedSaveName)
                .fileFormat(fileFormat)
                .finalObjectKey(persistedObjectKey)
                .build();
    }

    private CompleteUploadPlan prepareCompleteUpload(
            Long userIdx,
            String finalObjectKey,
            Long replaceFileId,
            UploadDto.CompleteReq request
    ) {
        Optional<FileInfo> existing = fileUpDownloadRepository.findByUser_IdxAndFileSavePath(userIdx, finalObjectKey);
        if (existing.isPresent()) {
            return new CompleteUploadPlan(existing, null, null, 0L, false);
        }

        FileInfo replaceTarget = resolveReplaceTarget(userIdx, replaceFileId).orElse(null);
        String replacedObjectKey = replaceTarget != null ? replaceTarget.getFileSavePath() : null;
        long replacedBytes = replaceTarget != null
                ? Math.max(0L, replaceTarget.getFileSize() == null ? 0L : replaceTarget.getFileSize())
                : 0L;
        boolean vaultDestination = (replaceTarget != null && replaceTarget.isVaultSpace())
                || uploadFolderService.isVaultUploadDestination(userIdx, request);
        return new CompleteUploadPlan(Optional.empty(), replaceFileId, replacedObjectKey, replacedBytes, vaultDestination);
    }

    private void persistCompletedUpload(
            Long userIdx,
            UploadDto.CompleteReq request,
            String fileOriginName,
            String fileFormat,
            long actualFileSize,
            String finalObjectKey,
            List<String> chunkObjectKeys,
            CompleteUploadPlan uploadPlan,
            VaultFileCryptoService.VaultEncryptionResult encryptionResult
    ) {
        CompleteUploadPlan safePlan = uploadPlan == null
                ? new CompleteUploadPlan(Optional.empty(), null, null, 0L, false)
                : uploadPlan;
        UploadObjectCleanupScheduler.deleteAfterRollback(uploadObjectStorageService, List.of(finalObjectKey));
        UploadObjectCleanupScheduler.deleteAfterRollback(uploadObjectStorageService, chunkObjectKeys);
        if (encryptionResult != null) {
            UploadObjectCleanupScheduler.deleteAfterRollback(
                    uploadObjectStorageService,
                    List.of(encryptionResult.encryptedObjectKey())
            );
        }
        ensureWithinStorageQuota(userIdx, Math.max(0L, actualFileSize - safePlan.replacedBytes()), finalObjectKey);

        if (safePlan.replaceFileId() != null) {
            FileInfo replaceTarget = resolveReplaceTarget(userIdx, safePlan.replaceFileId())
                    .orElseThrow(() -> BaseException.from(BaseResponseStatus.REQUEST_ERROR));
            fileVersionService.snapshotCurrent(replaceTarget);
        }
        saveFinalFileInfo(userIdx, request, fileOriginName, fileFormat, actualFileSize, finalObjectKey, encryptionResult);
        UploadObjectCleanupScheduler.deleteAfterCommit(uploadObjectStorageService, chunkObjectKeys);
        if (encryptionResult != null && !Objects.equals(encryptionResult.encryptedObjectKey(), finalObjectKey)) {
            UploadObjectCleanupScheduler.deleteAfterCommit(uploadObjectStorageService, List.of(finalObjectKey));
        }
        String storedObjectKey = encryptionResult != null ? encryptionResult.encryptedObjectKey() : finalObjectKey;
        if (safePlan.replaceFileId() != null) {
            deleteReplacedObjectAfterCommit(safePlan.replacedObjectKey(), storedObjectKey);
        }
    }

    public UploadDto.ActionRes abort(Long userIdx, UploadDto.AbortReq request) {
        validateUser(userIdx);
        cleanupExpiredUploadReservations();

        String uploadId = request != null && request.getUploadId() != null ? request.getUploadId().trim() : "";
        boolean abortedMultipart = false;
        if (!uploadId.isBlank() && request.getFinalObjectKey() != null && !request.getFinalObjectKey().isBlank()) {
            String ownedFinalKey = UploadObjectRules.normalizeOwnedObjectKey(userIdx, request.getFinalObjectKey());
            boolean persistedFile = fileUpDownloadRepository.findByUser_IdxAndFileSavePath(userIdx, ownedFinalKey).isPresent();
            if (!persistedFile) {
                long uploadedPartBytes = uploadObjectStorageService.sumMultipartUploadedBytes(ownedFinalKey, uploadId);
                if (uploadedPartBytes > 0L) {
                    recordDriveIngressQuietly(
                            userIdx,
                            DataTransferStatus.ABORTED,
                            uploadedPartBytes,
                            ownedFinalKey,
                            "aborted-upload"
                    );
                }
                uploadObjectStorageService.abortMultipartUpload(ownedFinalKey, uploadId);
                abortedMultipart = true;
            }
        }

        List<String> cleanupTargets = normalizeAbortTargets(userIdx, request);
        recordAbortedUploadBytes(userIdx, cleanupTargets, request != null ? request.getFinalObjectKey() : null);
        uploadObjectStorageService.deleteObjectKeys(cleanupTargets);
        if (request != null && request.getFinalObjectKey() != null && !request.getFinalObjectKey().isBlank()) {
            deleteVaultUploadSessionQuietly(UploadObjectRules.normalizeOwnedObjectKey(userIdx, request.getFinalObjectKey()));
        }
        releaseUploadQuota(request != null ? request.getFinalObjectKey() : null);

        return UploadDto.ActionRes.builder()
                .action("abort-upload")
                .affectedCount(cleanupTargets.size() + (abortedMultipart ? 1 : 0))
                .build();
    }

    public void synchronizeExpiredReservations() {
        cleanupExpiredUploadReservations();
    }

    public long getPendingReservedBytes() {
        try {
            return uploadReservationStore.totalReservedBytes();
        } catch (RuntimeException ignored) {
            return 0L;
        }
    }

    private void abortCreatedMultipartSessions(List<PendingMultipartSession> sessions) {
        if (sessions == null || sessions.isEmpty()) {
            return;
        }
        for (PendingMultipartSession session : sessions) {
            try {
                uploadObjectStorageService.abortMultipartUpload(session.finalObjectKey(), session.uploadId());
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void deleteCreatedVaultSessions(List<String> vaultObjectKeys) {
        if (vaultObjectKeys == null || vaultObjectKeys.isEmpty()) {
            return;
        }
        for (String objectKey : vaultObjectKeys) {
            deleteVaultUploadSessionQuietly(objectKey);
        }
    }

    private void deleteVaultUploadSessionQuietly(String finalObjectKey) {
        if (vaultUploadSessionStore != null && finalObjectKey != null && !finalObjectKey.isBlank()) {
            vaultUploadSessionStore.delete(finalObjectKey);
        }
    }

    private void cleanupFailedUpload(
            boolean nativeMultipart,
            String finalObjectKey,
            String uploadId,
            List<String> chunkObjectKeys,
            VaultFileCryptoService.VaultEncryptionResult encryptionResult
    ) {
        if (nativeMultipart) {
            uploadObjectStorageService.abortMultipartUpload(finalObjectKey, uploadId);
        }
        if (encryptionResult != null && !Objects.equals(encryptionResult.encryptedObjectKey(), finalObjectKey)) {
            UploadObjectCleanupScheduler.deleteQuietly(
                    uploadObjectStorageService,
                    List.of(encryptionResult.encryptedObjectKey())
            );
        }
        UploadObjectCleanupScheduler.deleteQuietly(uploadObjectStorageService, List.of(finalObjectKey));
        UploadObjectCleanupScheduler.deleteQuietly(uploadObjectStorageService, chunkObjectKeys);
        deleteVaultUploadSessionQuietly(finalObjectKey);
        releaseUploadQuota(finalObjectKey);
    }

    private boolean isVaultInitDestination(Long userIdx, UploadDto.InitReq request) {
        if (request == null) {
            return false;
        }
        if (resolveReplaceTarget(userIdx, request.getReplaceFileId()).map(FileInfo::isVaultSpace).orElse(false)) {
            return true;
        }
        return uploadFolderService.isVaultUploadDestination(userIdx, request);
    }

    // 업로드를 요청한 사용자의 ID(userIdx)와, 프론트에서 보낸 업로드 초기 요청 정보(request)를 받아서, 업로드용 응답 목록(List<ChunkRes>)을 만드는 메서드
    private List<UploadDto.ChunkRes> buildInitResponses(
            Long userIdx,
            UploadDto.InitReq request,
            List<PendingMultipartSession> createdMultipartSessions,
            List<String> createdVaultSessions
    ) {
        // 파일 원본이름 가져오기
        String fileOriginName = UploadObjectRules.normalizeOriginName(request.getFileOriginName());
        // 파일 포멧 가져오기
        String fileFormat = UploadObjectRules.normalizeFormat(request.getFileFormat(), fileOriginName);
        // 파일 경로 정리해서 가져오기(공백제거)
        String relativePath = normalizeRelativePath(request.getRelativePath(), fileOriginName);
        //
        Long parentId = normalizeParentId(request.getParentId());
        Long lastModified = normalizeLastModified(request.getLastModified());
        long fileSize = Math.max(0L, request.getFileSize() == null ? 0L : request.getFileSize());
        String contentType = normalizeContentType(request.getContentType());

        int partitionCount = calculatePartitionCount(fileSize);
        boolean partitioned = partitionCount > 1;
        boolean vaultDestination = isVaultInitDestination(userIdx, request);
        boolean useVaultStreaming = vaultDestination
                && vaultFileCryptoService != null
                && vaultUploadSessionStore != null
                && vaultFileCryptoService.supportsStreamingPartEncryption(CHUNK_SIZE_BYTES);

        String fileSaveName;
        String finalObjectKey;
        String uploadId = null;
        if (useVaultStreaming) {
            uploadFolderService.requireVaultUnlocked(userIdx);
            VaultFileCryptoService.PreparedVaultEncryption prepared =
                    vaultFileCryptoService.prepareStreamingEncryption(userIdx, fileSize);
            fileSaveName = prepared.encryptedSaveName();
            finalObjectKey = prepared.encryptedObjectKey();
            if (partitioned) {
                uploadId = uploadObjectStorageService.initiateMultipartUpload(finalObjectKey, "application/octet-stream");
                createdMultipartSessions.add(new PendingMultipartSession(finalObjectKey, uploadId));
            }
            long ttlSeconds = (long) uploadObjectStorageService.getPresignedUrlExpirySeconds() + RESERVATION_GRACE_SECONDS;
            vaultUploadSessionStore.save(
                    new VaultUploadSessionStore.VaultUploadSession(
                            userIdx,
                            finalObjectKey,
                            fileSaveName,
                            uploadId,
                            prepared.keyVersion(),
                            prepared.wrappedDek(),
                            prepared.noncePrefixBase64(),
                            prepared.chunkSize(),
                            prepared.plaintextSize(),
                            prepared.encryptedFileSize(),
                            partitionCount,
                            partitioned
                    ),
                    ttlSeconds
            );
            createdVaultSessions.add(finalObjectKey);
        } else {
            fileSaveName = buildFileSaveName(fileFormat);
            finalObjectKey = userIdx + "/" + fileSaveName;
            if (partitioned) {
                uploadId = uploadObjectStorageService.initiateMultipartUpload(finalObjectKey, contentType);
                createdMultipartSessions.add(new PendingMultipartSession(finalObjectKey, uploadId));
            }
        }

        List<UploadDto.ChunkRes> responses = new ArrayList<>();
        for (int index = 0; index < partitionCount; index += 1) {
            int partNumber = index + 1;
            String presignedUploadUrl;
            if (useVaultStreaming) {
                presignedUploadUrl = "/file/upload/vault-part?objectKey="
                        + URLEncoder.encode(finalObjectKey, StandardCharsets.UTF_8)
                        + "&partNumber="
                        + partNumber;
            } else {
                presignedUploadUrl = partitioned
                        ? uploadObjectStorageService.generatePresignedPartUploadUrl(finalObjectKey, uploadId, partNumber)
                        : uploadObjectStorageService.generatePresignedUploadUrl(finalObjectKey);
            }

            responses.add(UploadDto.ChunkRes.builder()
                    .fileOriginName(fileOriginName)
                    .fileSaveName(fileSaveName)
                    .fileFormat(fileFormat)
                    .fileSize(fileSize)
                    .contentType(contentType)
                    .parentId(parentId)
                    .relativePath(relativePath)
                    .lastModified(lastModified)
                    .presignedUploadUrl(presignedUploadUrl)
                    .presignedUrlExpiresIn(uploadObjectStorageService.getPresignedUrlExpirySeconds())
                    .objectKey(finalObjectKey)
                    .finalObjectKey(finalObjectKey)
                    .uploadId(uploadId)
                    .partNumber(partitioned ? partNumber : null)
                    .partitionIndex(partNumber)
                    .partitionCount(partitionCount)
                    .partitioned(partitioned)
                    .uploaded(false)
                    .vaultStreaming(useVaultStreaming)
                    .build());
        }
        return responses;
    }

    private void validateUser(Long userIdx) {
        if (userIdx == null || userIdx <= 0) {
            throw BaseException.from(BaseResponseStatus.REQUEST_ERROR);
        }
    }

    // 각각 파일에 대해 정상적인지 검사
    // 하나라도 걸리면 업로드 종료
    private void validate(UploadDto.InitReq request, long maxUploadFileBytes) {
        // 파일이 없을 경우
        if (request == null) {
            throw BaseException.from(BaseResponseStatus.FILE_EMPTY);
        }

        // 이름이 없을경우, 이름이 널일 경우
        String originName = request.getFileOriginName();
        String trimmedName = originName == null ? "" : originName.trim();
        if (trimmedName.isEmpty()) {
            throw BaseException.from(BaseResponseStatus.FILE_NAME_WRONG);
        }

        // 이름이 255자를 초과할 경우
        if (trimmedName.length() > MAX_FILE_NAME_LENGTH) {
            throw BaseException.from(
                    BaseResponseStatus.FILE_NAME_LENGTH_WRONG,
                    "파일 이름 길이가 허용 범위(255자)를 초과했습니다: " + summarizeName(trimmedName)
            );
        }

        // 경로 탐색 세그먼트(., ..), 경로 구분자(/, \\), 제어문자 등이 있을 경우
        if (isUnsafePathSegment(trimmedName)) {
            throw BaseException.from(
                    BaseResponseStatus.FILE_NAME_WRONG,
                    "파일 이름이 올바르지 않습니다: " + summarizeName(trimmedName)
            );
        }

        // 파일 사이즈가 업로드할 수 있는 최대값을 넘은 경우
        Long fileSize = request.getFileSize();
        if (fileSize != null && fileSize > maxUploadFileBytes) {
            throw BaseException.from(
                    BaseResponseStatus.FILE_SIZE_WRONG,
                    "최대 업로드 파일 크기를 초과했습니다: " + summarizeName(trimmedName)
            );
        }
    }

    private void validateCompleteRequest(UploadDto.CompleteReq request) {
        if (request == null) {
            throw BaseException.from(BaseResponseStatus.REQUEST_ERROR);
        }

        String trimmedName = request.getFileOriginName() == null ? "" : request.getFileOriginName().trim();
        if (trimmedName.isEmpty()) {
            throw BaseException.from(BaseResponseStatus.FILE_NAME_WRONG);
        }

        if (trimmedName.length() > MAX_FILE_NAME_LENGTH) {
            throw BaseException.from(
                    BaseResponseStatus.FILE_NAME_LENGTH_WRONG,
                    "파일 이름 길이가 허용 범위(255자)를 초과했습니다: " + summarizeName(trimmedName)
            );
        }

        if (isUnsafePathSegment(trimmedName)) {
            throw BaseException.from(
                    BaseResponseStatus.FILE_NAME_WRONG,
                    "파일 이름이 올바르지 않습니다: " + summarizeName(trimmedName)
            );
        }

        if (request.getFinalObjectKey() == null || request.getFinalObjectKey().isBlank()) {
            throw BaseException.from(BaseResponseStatus.REQUEST_ERROR);
        }
    }

    private boolean isUnsafePathSegment(String value) {
        return ".".equals(value)
                || "..".equals(value)
                || value.contains("/")
                || value.contains("\\")
                || value.contains("\u0000")
                || value.contains("\r")
                || value.contains("\n");
    }

    private String summarizeName(String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.length() <= 60) {
            return normalized;
        }
        return normalized.substring(0, 57) + "...";
    }

    // 사용자의 저장 용량(quota)을 초과하지 않는지 확인하는 메서드
    // additionalBytes = 이번 업로드 요청으로 추가될 파일 용량
    // ignoredReservationKey = 계산에서 제외할 예약 key (특정 예약 무시할 때 사용)
    private void ensureWithinStorageQuota(Long userIdx, long additionalBytes, String ignoredReservationKey) {
        // 사용자의 플랜의 최대 업로드 가능 용량을 가져옴, storagePlanService → 사용자 요금제/플랜 정보
        // totalQuotaBytes() → 총 저장 가능 용량
        long quotaBytes = storagePlanService.resolveQuota(userIdx).totalQuotaBytes();
        long usedBytes = resolveUsedStorageBytes(userIdx);
        long reservedBytes = resolveReservedStorageBytes(userIdx, ignoredReservationKey);

        if (quotaBytes > 0 && usedBytes + reservedBytes + Math.max(0L, additionalBytes) > quotaBytes) {
            throw BaseException.from(BaseResponseStatus.STORAGE_QUOTA_EXCEEDED);
        }
    }

    private long resolveUsedStorageBytes(Long userIdx) {
        Long usedBytes = fileUpDownloadRepository.sumStoredFileBytesByUser(userIdx, FileNodeType.FILE);
        return Math.max(0L, usedBytes == null ? 0L : usedBytes) + fileVersionLifecycleService.sumStoredVersionBytes(userIdx);
    }

    private long resolveReservedStorageBytes(Long userIdx, String ignoredReservationKey) {
        return uploadReservationStore.reservedBytes(userIdx, ignoredReservationKey);
    }

    private void reservePendingUploadQuota(
            Long userIdx,
            StoragePlanService.StorageQuota storageQuota,
            List<PendingUploadReservation> pendingReservations
    ) {
        if (pendingReservations == null || pendingReservations.isEmpty()) {
            return;
        }

        List<UploadReservationStore.ReservationCandidate> candidates = pendingReservations.stream()
                .filter(Objects::nonNull)
                .map(reservation -> new UploadReservationStore.ReservationCandidate(
                        reservation.finalObjectKey(),
                        reservation.fileSize()
                ))
                .toList();
        long expiresAtMillis = System.currentTimeMillis()
                + ((long) uploadObjectStorageService.getPresignedUrlExpirySeconds() + RESERVATION_GRACE_SECONDS) * 1000L;
        long usedBytes = resolveUsedStorageBytes(userIdx);
        boolean reserved = uploadReservationStore.reserve(
                userIdx,
                storageQuota.totalQuotaBytes(),
                usedBytes,
                candidates,
                expiresAtMillis
        );

        if (!reserved) {
            throw BaseException.from(BaseResponseStatus.STORAGE_QUOTA_EXCEEDED);
        }
    }

    private void releaseUploadQuota(String finalObjectKey) {
        try {
            uploadReservationStore.release(finalObjectKey);
        } catch (RuntimeException ignored) {
        }
    }

    private void cleanupExpiredUploadReservations() {
        uploadReservationStore.cleanupExpiredReservations();
    }
    private int calculatePartitionCount(long fileSize) {
        if (fileSize <= PARTITION_SIZE_BYTES) {
            return 1;
        }

        long partitionCount = (fileSize + CHUNK_SIZE_BYTES - 1) / CHUNK_SIZE_BYTES;
        long remainder = fileSize % CHUNK_SIZE_BYTES;
        if (partitionCount > 1 && remainder > 0 && remainder <= MIN_FINAL_PARTITION_SIZE_BYTES) {
            return (int) (partitionCount - 1);
        }

        return (int) partitionCount;
    }

    private String buildFileSaveName(String fileFormat) {
        return UUID.randomUUID() + "." + fileFormat;
    }

    private String buildPartitionObjectKey(String basicPath, String partitionBase, String fileFormat, int partitionIndex, int partitionCount) {
        return basicPath
                + "tmp/"
                + partitionBase
                + ".part"
                + String.format("%05d", partitionIndex + 1)
                + "of"
                + String.format("%05d", partitionCount)
                + "."
                + fileFormat;
    }

    private String normalizeContentType(String contentType) {
        String normalized = contentType == null ? "" : contentType.trim();
        return normalized.isEmpty() ? "application/octet-stream" : normalized;
    }

    // 파일의 상대 경로를 정리(일반, 일관적을 정리하기)
    private String normalizeRelativePath(String relativePath, String fallbackFileName) {
        // 프론트에서 전달된 상대 경로가(relativePath)가 널이면, 빈문자열("")으로 변경
        String normalized = relativePath == null ? "" : relativePath.trim();
        if (normalized.isEmpty()) {
            // 문제가 없을 경우 받은 이름 그대로 전달
            return fallbackFileName;
        }
        // Todo : 나중에 리눅스 서버에 넣을 경우 수정하기 | 근데 내 서버 쓸거라 안해도 되긴하지 않을까?
        // 받은 내용은 역슬래시(리눅스 등) 일 경우 슬래시(윈도우 기반으로 변경)
        return normalized.replace("\\", "/");
    }

    private Long normalizeLastModified(Long lastModified) {
        if (lastModified == null || lastModified < 0) {
            return 0L;
        }
        return lastModified;
    }

    private Long normalizeParentId(Long parentId) {
        return parentId == null || parentId <= 0 ? null : parentId;
    }

    private List<String> normalizeAbortTargets(Long userIdx, UploadDto.AbortReq request) {
        if (request == null) {
            return List.of();
        }

        List<String> cleanupTargets = new ArrayList<>();
        if (request.getFinalObjectKey() != null && !request.getFinalObjectKey().isBlank()) {
            String finalObjectKey = UploadObjectRules.normalizeOwnedObjectKey(userIdx, request.getFinalObjectKey());
            boolean persistedFile = fileUpDownloadRepository.findByUser_IdxAndFileSavePath(userIdx, finalObjectKey).isPresent();
            if (!persistedFile) {
                cleanupTargets.add(finalObjectKey);
            }
        }

        cleanupTargets.addAll(UploadObjectRules.normalizeOwnedObjectKeys(userIdx, request.getChunkObjectKeys()));
        return cleanupTargets.stream().distinct().toList();
    }

    private FileInfo saveFinalFileInfo(
            Long userIdx,
            UploadDto.CompleteReq request,
            String fileOriginName,
            String fileFormat,
            long fileSize,
            String finalObjectKey,
            VaultFileCryptoService.VaultEncryptionResult encryptionResult
    ) {
        if (encryptionResult == null) {
            return uploadFolderService.saveCompletedUpload(
                    userIdx,
                    request,
                    fileOriginName,
                    fileFormat,
                    fileSize,
                    finalObjectKey
            );
        }
        return uploadFolderService.saveCompletedUpload(
                userIdx,
                request,
                fileOriginName,
                fileFormat,
                fileSize,
                finalObjectKey,
                encryptionResult
        );
    }

    private Optional<FileInfo> resolveReplaceTarget(Long userIdx, Long replaceFileId) {
        if (replaceFileId == null) {
            return Optional.empty();
        }
        FileInfo target = fileUpDownloadRepository.findByIdxAndUser_Idx(replaceFileId, userIdx)
                .orElseThrow(() -> BaseException.from(BaseResponseStatus.REQUEST_ERROR));
        if (target.getNodeType() != FileNodeType.FILE || target.isTrashed() || target.isLockedFile()) {
            throw BaseException.from(BaseResponseStatus.REQUEST_ERROR);
        }
        return Optional.of(target);
    }

    private void deleteReplacedObjectAfterCommit(String replacedObjectKey, String finalObjectKey) {
        if (replacedObjectKey == null || replacedObjectKey.isBlank() || Objects.equals(replacedObjectKey, finalObjectKey)) {
            return;
        }
        UploadObjectCleanupScheduler.deleteAfterCommit(uploadObjectStorageService, List.of(replacedObjectKey));
    }

    private void recordAbortedUploadBytes(Long userIdx, List<String> objectKeys, String finalObjectKey) {
        long uploadedBytes = uploadObjectStorageService.sumExistingObjectSizes(objectKeys);
        if (uploadedBytes <= 0L) {
            return;
        }

        recordDriveIngressQuietly(
                userIdx,
                DataTransferStatus.ABORTED,
                uploadedBytes,
                finalObjectKey,
                "aborted-upload"
        );
    }

    private void recordDriveIngressQuietly(
            Long userIdx,
            DataTransferStatus status,
            long bytes,
            String objectKey,
            String referenceLabel
    ) {
        try {
            storageAnalyticsService.recordIngress(
                    userIdx,
                    DataTransferSource.DRIVE_UPLOAD,
                    status,
                    bytes,
                    objectKey,
                    referenceLabel
            );
        } catch (RuntimeException ignored) {
        }
    }

    private record PendingUploadReservation(String finalObjectKey, long fileSize) {
    }

}
