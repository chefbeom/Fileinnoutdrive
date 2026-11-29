package com.example.WaffleBear.file.upload;

import com.example.WaffleBear.common.exception.BaseException;
import com.example.WaffleBear.common.model.BaseResponseStatus;
import com.example.WaffleBear.config.MinioMultipartClient;
import com.example.WaffleBear.config.MinioPresignedUrlService;
import com.example.WaffleBear.config.MinioProperties;
import com.example.WaffleBear.file.upload.dto.UploadDto;
import com.google.common.collect.HashMultimap;
import io.minio.ComposeObjectArgs;
import io.minio.ComposeSource;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.RemoveObjectsArgs;
import io.minio.Result;
import io.minio.StatObjectArgs;
import io.minio.http.Method;
import io.minio.messages.DeleteObject;
import io.minio.messages.Item;
import io.minio.messages.Part;
import lombok.RequiredArgsConstructor;
import okhttp3.ConnectionPool;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSink;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class UploadObjectStorageService {
    private static final int STORAGE_IO_PARALLELISM = 8;
    private static final int DELETE_BATCH_LIMIT = 1000;
    private static final int STREAM_COPY_BUFFER_BYTES = 64 * 1024;
    private static final MediaType OCTET_STREAM_MEDIA_TYPE = MediaType.get("application/octet-stream");
    private static final ExecutorService STORAGE_IO_EXECUTOR = Executors.newFixedThreadPool(
            STORAGE_IO_PARALLELISM,
            runnable -> {
                Thread thread = new Thread(runnable, "upload-storage-io");
                thread.setDaemon(true);
                return thread;
            }
    );

    private final MinioClient minioClient;
    private final MinioPresignedUrlService minioPresignedUrlService;
    private final MinioMultipartClient minioMultipartClient;
    private final MinioProperties minioProperties;

    @Autowired(required = false)
    @Qualifier("vaultStreamingHttpClient")
    private OkHttpClient vaultStreamingHttpClient;

    private volatile OkHttpClient fallbackStreamingHttpClient;

    void setVaultStreamingHttpClientForTest(OkHttpClient client) {
        this.vaultStreamingHttpClient = client;
    }

    private OkHttpClient resolveStreamingHttpClient() {
        OkHttpClient configured = this.vaultStreamingHttpClient;
        if (configured != null) {
            return configured;
        }
        OkHttpClient fallback = this.fallbackStreamingHttpClient;
        if (fallback == null) {
            synchronized (this) {
                fallback = this.fallbackStreamingHttpClient;
                if (fallback == null) {
                    fallback = new OkHttpClient.Builder()
                            .connectTimeout(15, TimeUnit.SECONDS)
                            .writeTimeout(300, TimeUnit.SECONDS)
                            .readTimeout(300, TimeUnit.SECONDS)
                            .callTimeout(1800, TimeUnit.SECONDS)
                            .retryOnConnectionFailure(false)
                            .connectionPool(new ConnectionPool(16, 2, TimeUnit.MINUTES))
                            .build();
                    this.fallbackStreamingHttpClient = fallback;
                }
            }
        }
        return fallback;
    }

    public int getPresignedUrlExpirySeconds() {
        return minioProperties.getPresignedUrlExpirySeconds();
    }

    public String generatePresignedUploadUrl(String objectKey) {
        try {
            return minioPresignedUrlService.getPresignedObjectUrl(
                    GetPresignedObjectUrlArgs.builder()
                            .method(Method.PUT)
                            .bucket(minioProperties.getBucket_cloud())
                            .object(objectKey)
                            .expiry(minioProperties.getPresignedUrlExpirySeconds())
                            .build()
            );
        } catch (Exception e) {
            throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
        }
    }

    public String initiateMultipartUpload(String objectKey, String contentType) {
        try {
            HashMultimap<String, String> headers = HashMultimap.create();
            String normalizedContentType = (contentType == null || contentType.isBlank())
                    ? "application/octet-stream"
                    : contentType.trim();
            headers.put("Content-Type", normalizedContentType);

            String uploadId = minioMultipartClient.createMultipartUpload(
                    minioProperties.getBucket_cloud(),
                    resolveRegionOrNull(),
                    objectKey,
                    headers
            );
            if (uploadId == null || uploadId.isBlank()) {
                throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
            }
            return uploadId;
        } catch (BaseException exception) {
            throw exception;
        } catch (Exception e) {
            throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
        }
    }

    public String generatePresignedPartUploadUrl(String objectKey, String uploadId, int partNumber) {
        if (objectKey == null || objectKey.isBlank() || uploadId == null || uploadId.isBlank() || partNumber < 1) {
            throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
        }
        try {
            return minioPresignedUrlService.getPresignedObjectUrl(
                    GetPresignedObjectUrlArgs.builder()
                            .method(Method.PUT)
                            .bucket(minioProperties.getBucket_cloud())
                            .object(objectKey)
                            .expiry(minioProperties.getPresignedUrlExpirySeconds())
                            .extraQueryParams(Map.of(
                                    "uploadId", uploadId,
                                    "partNumber", String.valueOf(partNumber)
                            ))
                            .build()
            );
        } catch (Exception e) {
            throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
        }
    }

    public String uploadEncryptedStreamPart(
            String objectKey,
            String uploadId,
            int partNumber,
            InputStream encryptedStream,
            long encryptedContentLength
    ) {
        if (objectKey == null || objectKey.isBlank() || encryptedStream == null || encryptedContentLength < 0L) {
            throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
        }
        boolean multipart = uploadId != null && !uploadId.isBlank();
        if (multipart && partNumber < 1) {
            throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
        }

        try {
            GetPresignedObjectUrlArgs.Builder argsBuilder = GetPresignedObjectUrlArgs.builder()
                    .method(Method.PUT)
                    .bucket(minioProperties.getBucket_cloud())
                    .object(objectKey)
                    .expiry(minioProperties.getPresignedUrlExpirySeconds());
            if (multipart) {
                argsBuilder.extraQueryParams(Map.of(
                        "uploadId", uploadId,
                        "partNumber", String.valueOf(partNumber)
                ));
            }
            String internalPutUrl = minioClient.getPresignedObjectUrl(argsBuilder.build());
            RequestBody streamingBody = new RequestBody() {
                @Override
                public MediaType contentType() {
                    return OCTET_STREAM_MEDIA_TYPE;
                }

                @Override
                public long contentLength() {
                    return encryptedContentLength;
                }

                @Override
                public boolean isOneShot() {
                    return true;
                }

                @Override
                public void writeTo(BufferedSink sink) throws IOException {
                    byte[] buffer = new byte[STREAM_COPY_BUFFER_BYTES];
                    long totalWritten = 0L;
                    int read;
                    while ((read = encryptedStream.read(buffer)) != -1) {
                        totalWritten += read;
                        if (totalWritten > encryptedContentLength) {
                            throw new IOException("Encrypted vault part exceeded declared length " + encryptedContentLength);
                        }
                        sink.write(buffer, 0, read);
                    }
                    if (totalWritten != encryptedContentLength) {
                        throw new IOException(
                                "Encrypted vault part length mismatch: expected " + encryptedContentLength + ", wrote " + totalWritten
                        );
                    }
                }
            };

            Request putRequest = new Request.Builder()
                    .url(internalPutUrl)
                    .put(streamingBody)
                    .header("Content-Type", OCTET_STREAM_MEDIA_TYPE.toString())
                    .build();

            try (Response response = resolveStreamingHttpClient().newCall(putRequest).execute()) {
                if (!response.isSuccessful()) {
                    throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
                }
                String eTag = response.header("ETag");
                return eTag == null ? "" : eTag.trim();
            }
        } catch (BaseException exception) {
            throw exception;
        } catch (Exception e) {
            throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
        }
    }

    public void completeMultipartUpload(
            String finalObjectKey,
            String uploadId,
            List<UploadDto.CompletedPart> clientParts
    ) {
        if (finalObjectKey == null || finalObjectKey.isBlank() || uploadId == null || uploadId.isBlank()) {
            throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
        }

        try {
            List<Part> resolvedParts = resolveMultipartParts(finalObjectKey, uploadId, clientParts);
            Part[] partsArray = resolvedParts.toArray(new Part[0]);
            minioMultipartClient.completeMultipartUpload(
                    minioProperties.getBucket_cloud(),
                    resolveRegionOrNull(),
                    finalObjectKey,
                    uploadId,
                    partsArray
            );
        } catch (BaseException exception) {
            throw exception;
        } catch (Exception e) {
            throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
        }
    }

    public void abortMultipartUpload(String finalObjectKey, String uploadId) {
        if (finalObjectKey == null || finalObjectKey.isBlank() || uploadId == null || uploadId.isBlank()) {
            return;
        }
        try {
            minioMultipartClient.abortMultipartUpload(
                    minioProperties.getBucket_cloud(),
                    resolveRegionOrNull(),
                    finalObjectKey,
                    uploadId
            );
        } catch (Exception ignored) {
        }
    }

    public long sumMultipartUploadedBytes(String finalObjectKey, String uploadId) {
        if (finalObjectKey == null || finalObjectKey.isBlank() || uploadId == null || uploadId.isBlank()) {
            return 0L;
        }
        try {
            List<Part> parts = minioMultipartClient.listAllParts(
                    minioProperties.getBucket_cloud(),
                    resolveRegionOrNull(),
                    finalObjectKey,
                    uploadId
            );
            if (parts == null || parts.isEmpty()) {
                return 0L;
            }
            return parts.stream()
                    .filter(Objects::nonNull)
                    .mapToLong(part -> Math.max(0L, part.partSize()))
                    .sum();
        } catch (Exception ignored) {
            return 0L;
        }
    }

    private List<Part> resolveMultipartParts(
            String finalObjectKey,
            String uploadId,
            List<UploadDto.CompletedPart> clientParts
    ) throws Exception {
        Map<Integer, String> clientEtagByPartNumber = new HashMap<>();
        Set<Integer> expectedPartNumbers = new HashSet<>();
        boolean missingClientEtag = clientParts == null || clientParts.isEmpty();

        if (clientParts != null) {
            for (UploadDto.CompletedPart clientPart : clientParts) {
                if (clientPart == null || clientPart.getPartNumber() == null || clientPart.getPartNumber() < 1) {
                    missingClientEtag = true;
                    continue;
                }
                int partNumber = clientPart.getPartNumber();
                expectedPartNumbers.add(partNumber);
                String eTag = clientPart.getETag() == null ? "" : clientPart.getETag().trim();
                if (eTag.isEmpty()) {
                    missingClientEtag = true;
                } else {
                    clientEtagByPartNumber.put(partNumber, eTag);
                }
            }
        }

        if (!missingClientEtag && !clientEtagByPartNumber.isEmpty()
                && clientEtagByPartNumber.size() == expectedPartNumbers.size()) {
            return clientEtagByPartNumber.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .map(entry -> new Part(entry.getKey(), entry.getValue()))
                    .toList();
        }

        List<Part> listedParts = minioMultipartClient.listAllParts(
                minioProperties.getBucket_cloud(),
                resolveRegionOrNull(),
                finalObjectKey,
                uploadId
        );
        if (listedParts == null || listedParts.isEmpty()) {
            throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
        }

        List<Part> sortedServerParts = listedParts.stream()
                .filter(Objects::nonNull)
                .filter(part -> part.partNumber() >= 1 && part.etag() != null && !part.etag().isBlank())
                .sorted(Comparator.comparingInt(Part::partNumber))
                .toList();
        if (sortedServerParts.isEmpty()) {
            throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
        }

        if (!expectedPartNumbers.isEmpty()) {
            Set<Integer> listedPartNumbers = new HashSet<>();
            for (Part part : sortedServerParts) {
                listedPartNumbers.add(part.partNumber());
            }
            if (!listedPartNumbers.containsAll(expectedPartNumbers)) {
                throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
            }
        }

        return sortedServerParts;
    }

    private String resolveRegionOrNull() {
        String region = minioProperties.getRegion();
        return (region == null || region.isBlank()) ? null : region.trim();
    }

    public boolean objectExists(String objectKey) {
        try {
            minioClient.statObject(
                    StatObjectArgs.builder()
                            .bucket(minioProperties.getBucket_cloud())
                            .object(objectKey)
                            .build()
            );
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public void ensureUploadedObjectExists(String objectKey) {
        if (!objectExists(objectKey)) {
            throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
        }
    }

    public void ensureAllUploaded(List<String> chunkObjectKeys) {
        if (chunkObjectKeys == null || chunkObjectKeys.isEmpty()) {
            return;
        }

        List<String> distinctKeys = chunkObjectKeys.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(key -> !key.isBlank())
                .distinct()
                .toList();
        if (distinctKeys.isEmpty()) {
            return;
        }

        Boolean listedMatch = checkAllUploadedViaPrefixList(distinctKeys);
        if (listedMatch != null) {
            if (!listedMatch) {
                throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
            }
            return;
        }

        boolean missingChunk;
        if (distinctKeys.size() <= 2) {
            missingChunk = distinctKeys.stream().anyMatch(objectKey -> !objectExists(objectKey));
        } else {
            List<CompletableFuture<Boolean>> checks = distinctKeys.stream()
                    .map(objectKey -> CompletableFuture.supplyAsync(() -> objectExists(objectKey), STORAGE_IO_EXECUTOR))
                    .toList();
            missingChunk = checks.stream()
                    .map(CompletableFuture::join)
                    .anyMatch(exists -> !Boolean.TRUE.equals(exists));
        }
        if (missingChunk) {
            throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
        }
    }

    private Boolean checkAllUploadedViaPrefixList(List<String> distinctKeys) {
        if (distinctKeys.size() < 4) {
            return null;
        }

        String commonPrefix = findSafeCommonPrefix(distinctKeys);
        if (commonPrefix == null) {
            return null;
        }

        try {
            Iterable<Result<Item>> results = minioClient.listObjects(
                    ListObjectsArgs.builder()
                            .bucket(minioProperties.getBucket_cloud())
                            .prefix(commonPrefix)
                            .recursive(true)
                            .build()
            );
            if (results == null) {
                return null;
            }

            Set<String> expected = new HashSet<>(distinctKeys);
            Set<String> found = new HashSet<>(expected.size());
            for (Result<Item> result : results) {
                Item item = result.get();
                if (item != null && !item.isDir() && expected.contains(item.objectName())) {
                    found.add(item.objectName());
                    if (found.size() == expected.size()) {
                        return true;
                    }
                }
            }
            return found.size() == expected.size();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String findSafeCommonPrefix(List<String> keys) {
        String prefix = keys.get(0);
        for (int i = 1; i < keys.size(); i++) {
            String next = keys.get(i);
            int maxLen = Math.min(prefix.length(), next.length());
            int matchLen = 0;
            while (matchLen < maxLen && prefix.charAt(matchLen) == next.charAt(matchLen)) {
                matchLen++;
            }
            prefix = prefix.substring(0, matchLen);
            if (prefix.isEmpty()) {
                return null;
            }
        }

        int firstSlash = prefix.indexOf('/');
        if (firstSlash < 0 || prefix.length() <= firstSlash + 2) {
            return null;
        }
        return prefix;
    }

    public void composeFinalObject(String finalObjectKey, List<String> chunkObjectKeys) {
        try {
            List<ComposeSource> sources = chunkObjectKeys.stream()
                    .map(objectKey -> ComposeSource.builder()
                            .bucket(minioProperties.getBucket_cloud())
                            .object(objectKey)
                            .build())
                    .toList();

            minioClient.composeObject(
                    ComposeObjectArgs.builder()
                            .bucket(minioProperties.getBucket_cloud())
                            .object(finalObjectKey)
                            .sources(sources)
                            .build()
            );
        } catch (Exception e) {
            throw BaseException.from(BaseResponseStatus.FILE_UPLOADURL_FAIL);
        }
    }

    public void deleteObjectKeys(Collection<String> objectKeys) {
        List<String> deleteObjectKeys = UploadObjectRules.normalizeDeleteObjectKeys(objectKeys);
        if (deleteObjectKeys.isEmpty()) {
            return;
        }

        for (int start = 0; start < deleteObjectKeys.size(); start += DELETE_BATCH_LIMIT) {
            List<String> batch = deleteObjectKeys.subList(
                    start,
                    Math.min(deleteObjectKeys.size(), start + DELETE_BATCH_LIMIT)
            );
            try {
                List<DeleteObject> deleteTargets = batch.stream()
                        .map(DeleteObject::new)
                        .toList();

                Iterable<Result<io.minio.messages.DeleteError>> results = minioClient.removeObjects(
                        RemoveObjectsArgs.builder()
                                .bucket(minioProperties.getBucket_cloud())
                                .objects(deleteTargets)
                                .build()
                );

                if (results != null) {
                    for (Result<io.minio.messages.DeleteError> result : results) {
                        result.get();
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    public long sumExistingObjectSizes(List<String> objectKeys) {
        if (objectKeys == null || objectKeys.isEmpty()) {
            return 0L;
        }

        List<String> distinctKeys = objectKeys.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .distinct()
                .toList();
        if (distinctKeys.isEmpty()) {
            return 0L;
        }
        if (distinctKeys.size() <= 2) {
            return distinctKeys.stream()
                    .mapToLong(this::statObjectSize)
                    .sum();
        }

        List<CompletableFuture<Long>> futures = distinctKeys.stream()
                .map(key -> CompletableFuture.supplyAsync(() -> statObjectSize(key), STORAGE_IO_EXECUTOR))
                .toList();
        long total = 0L;
        for (CompletableFuture<Long> future : futures) {
            try {
                total += future.join();
            } catch (CompletionException ignored) {
            }
        }
        return total;
    }

    public long resolveCompletedObjectSize(String finalObjectKey, long expectedFileSize) {
        long actualFileSize = statObjectSize(finalObjectKey);
        if (actualFileSize > 0L) {
            return actualFileSize;
        }
        return Math.max(0L, expectedFileSize);
    }

    public long getObjectSize(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return -1L;
        }
        try {
            return Math.max(0L, minioClient.statObject(
                    StatObjectArgs.builder()
                            .bucket(minioProperties.getBucket_cloud())
                            .object(objectKey)
                            .build()
            ).size());
        } catch (Exception exception) {
            return -1L;
        }
    }

    private long statObjectSize(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return 0L;
        }

        try {
            return Math.max(0L, minioClient.statObject(
                    StatObjectArgs.builder()
                            .bucket(minioProperties.getBucket_cloud())
                            .object(objectKey)
                            .build()
            ).size());
        } catch (Exception exception) {
            return 0L;
        }
    }
}