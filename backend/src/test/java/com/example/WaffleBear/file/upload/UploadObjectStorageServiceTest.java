package com.example.WaffleBear.file.upload;

import com.example.WaffleBear.common.exception.BaseException;
import com.example.WaffleBear.config.MinioMultipartClient;
import com.example.WaffleBear.config.MinioPresignedUrlService;
import com.example.WaffleBear.config.MinioProperties;
import com.example.WaffleBear.file.crypto.VaultChunkCrypto;
import com.example.WaffleBear.file.upload.dto.UploadDto;
import com.sun.net.httpserver.HttpServer;
import io.minio.ComposeObjectArgs;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.ObjectWriteResponse;
import io.minio.RemoveObjectsArgs;
import io.minio.Result;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import io.minio.messages.Item;
import io.minio.messages.Part;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.security.SecureRandom;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UploadObjectStorageServiceTest {

    @Mock
    private MinioClient minioClient;

    @Mock
    private MinioPresignedUrlService minioPresignedUrlService;

    @Mock
    private MinioMultipartClient minioMultipartClient;

    @Mock
    private MinioProperties minioProperties;

    @InjectMocks
    private UploadObjectStorageService storageService;

    @Test
    void generatePresignedUploadUrlDelegatesToPresignedClient() throws Exception {
        when(minioProperties.getBucket_cloud()).thenReturn("fileinnout-test");
        when(minioProperties.getPresignedUrlExpirySeconds()).thenReturn(1800);
        when(minioPresignedUrlService.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class)))
                .thenReturn("http://upload.example/7/file.bin");

        String url = storageService.generatePresignedUploadUrl("7/file.bin");

        assertThat(url).isEqualTo("http://upload.example/7/file.bin");
    }

    @Test
    void ensureAllUploadedFailsWhenAnyChunkIsMissing() throws Exception {
        when(minioProperties.getBucket_cloud()).thenReturn("fileinnout-test");
        when(minioClient.statObject(any(StatObjectArgs.class)))
                .thenReturn(mock(StatObjectResponse.class))
                .thenThrow(new RuntimeException("missing"));

        assertThatThrownBy(() -> storageService.ensureAllUploaded(List.of("7/tmp/a", "7/tmp/b")))
                .isInstanceOf(BaseException.class);
    }

    @Test
    void composeFinalObjectUsesConfiguredCloudBucket() throws Exception {
        when(minioProperties.getBucket_cloud()).thenReturn("fileinnout-test");

        storageService.composeFinalObject("7/final.bin", List.of("7/tmp/a", "7/tmp/b"));

        verify(minioClient).composeObject(any(ComposeObjectArgs.class));
    }

    @Test
    void deleteObjectKeysSkipsBlankKeys() throws Exception {
        storageService.deleteObjectKeys(List.of(" ", ""));

        verify(minioClient, never()).removeObjects(any(RemoveObjectsArgs.class));
    }

    @Test
    void ensureAllUploadedUsesSinglePrefixListWhenAvailable() throws Exception {
        when(minioProperties.getBucket_cloud()).thenReturn("fileinnout-test");
        Item item1 = mock(Item.class);
        Item item2 = mock(Item.class);
        Item item3 = mock(Item.class);
        Item item4 = mock(Item.class);
        when(item1.isDir()).thenReturn(false);
        when(item1.objectName()).thenReturn("7/tmp/batch.part00001of00004.mp4");
        when(item2.isDir()).thenReturn(false);
        when(item2.objectName()).thenReturn("7/tmp/batch.part00002of00004.mp4");
        when(item3.isDir()).thenReturn(false);
        when(item3.objectName()).thenReturn("7/tmp/batch.part00003of00004.mp4");
        when(item4.isDir()).thenReturn(false);
        when(item4.objectName()).thenReturn("7/tmp/batch.part00004of00004.mp4");

        @SuppressWarnings("unchecked")
        Result<Item> r1 = mock(Result.class);
        @SuppressWarnings("unchecked")
        Result<Item> r2 = mock(Result.class);
        @SuppressWarnings("unchecked")
        Result<Item> r3 = mock(Result.class);
        @SuppressWarnings("unchecked")
        Result<Item> r4 = mock(Result.class);
        when(r1.get()).thenReturn(item1);
        when(r2.get()).thenReturn(item2);
        when(r3.get()).thenReturn(item3);
        when(r4.get()).thenReturn(item4);
        when(minioClient.listObjects(any(ListObjectsArgs.class))).thenReturn(List.of(r1, r2, r3, r4));

        storageService.ensureAllUploaded(List.of(
                "7/tmp/batch.part00001of00004.mp4",
                "7/tmp/batch.part00002of00004.mp4",
                "7/tmp/batch.part00003of00004.mp4",
                "7/tmp/batch.part00004of00004.mp4"
        ));

        verify(minioClient).listObjects(any(ListObjectsArgs.class));
        verify(minioClient, never()).statObject(any(StatObjectArgs.class));
    }

    @Test
    void sumExistingObjectSizesStatsDistinctNonBlankKeys() throws Exception {
        StatObjectResponse first = mock(StatObjectResponse.class);
        StatObjectResponse second = mock(StatObjectResponse.class);
        when(first.size()).thenReturn(10L);
        when(second.size()).thenReturn(20L);
        when(minioProperties.getBucket_cloud()).thenReturn("fileinnout-test");
        when(minioClient.statObject(any(StatObjectArgs.class)))
                .thenReturn(first)
                .thenReturn(second);

        long total = storageService.sumExistingObjectSizes(List.of("7/a", " 7/a ", "7/b", " "));

        assertThat(total).isEqualTo(30L);
        verify(minioClient, org.mockito.Mockito.times(2)).statObject(any(StatObjectArgs.class));
    }

    @Test
    void initiateMultipartUploadAndGeneratePartPresignedUrlDelegateToMultipartClient() throws Exception {
        when(minioProperties.getBucket_cloud()).thenReturn("fileinnout-test");
        when(minioProperties.getRegion()).thenReturn("us-east-1");
        when(minioProperties.getPresignedUrlExpirySeconds()).thenReturn(1800);
        when(minioMultipartClient.createMultipartUpload(eq("fileinnout-test"), eq("us-east-1"), eq("7/final.mp4"), any()))
                .thenReturn("upload-id-123");
        when(minioPresignedUrlService.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class)))
                .thenReturn("http://minio.local/7/final.mp4?uploadId=upload-id-123&partNumber=2");

        String uploadId = storageService.initiateMultipartUpload("7/final.mp4", "video/mp4");
        String partUrl = storageService.generatePresignedPartUploadUrl("7/final.mp4", uploadId, 2);

        assertThat(uploadId).isEqualTo("upload-id-123");
        assertThat(partUrl).contains("uploadId=upload-id-123").contains("partNumber=2");
        ArgumentCaptor<GetPresignedObjectUrlArgs> argsCaptor = ArgumentCaptor.forClass(GetPresignedObjectUrlArgs.class);
        verify(minioPresignedUrlService).getPresignedObjectUrl(argsCaptor.capture());
        assertThat(argsCaptor.getValue().extraQueryParams().get("uploadId")).containsExactly("upload-id-123");
        assertThat(argsCaptor.getValue().extraQueryParams().get("partNumber")).containsExactly("2");
    }

    @Test
    void completeMultipartUploadUsesSortedClientEtagsWithoutListingParts() throws Exception {
        when(minioProperties.getBucket_cloud()).thenReturn("fileinnout-test");
        when(minioProperties.getRegion()).thenReturn("");
        when(minioMultipartClient.completeMultipartUpload(any(), any(), any(), any(), any()))
                .thenReturn(mock(ObjectWriteResponse.class));

        storageService.completeMultipartUpload(
                "7/final.mp4",
                "upload-1",
                List.of(
                        UploadDto.CompletedPart.builder().partNumber(2).eTag("\"etag-2\"").build(),
                        UploadDto.CompletedPart.builder().partNumber(1).eTag("\"etag-1\"").build()
                )
        );

        verify(minioMultipartClient, never()).listAllParts(any(), any(), any(), any());
        ArgumentCaptor<Part[]> partsCaptor = ArgumentCaptor.forClass(Part[].class);
        verify(minioMultipartClient).completeMultipartUpload(
                eq("fileinnout-test"),
                isNull(),
                eq("7/final.mp4"),
                eq("upload-1"),
                partsCaptor.capture()
        );
        Part[] submitted = partsCaptor.getValue();
        assertThat(submitted).hasSize(2);
        assertThat(submitted[0].partNumber()).isEqualTo(1);
        assertThat(submitted[0].etag()).isEqualTo("etag-1");
        assertThat(submitted[1].partNumber()).isEqualTo(2);
        assertThat(submitted[1].etag()).isEqualTo("etag-2");
    }

    @Test
    void completeMultipartUploadFallsBackToListAllPartsWhenClientEtagIsMissing() throws Exception {
        when(minioProperties.getBucket_cloud()).thenReturn("fileinnout-test");
        when(minioProperties.getRegion()).thenReturn(null);
        when(minioMultipartClient.listAllParts("fileinnout-test", null, "7/final.mp4", "upload-2"))
                .thenReturn(List.of(
                        new Part(2, "\"srv-etag-2\""),
                        new Part(1, "\"srv-etag-1\"")
                ));
        when(minioMultipartClient.completeMultipartUpload(any(), any(), any(), any(), any()))
                .thenReturn(mock(ObjectWriteResponse.class));

        storageService.completeMultipartUpload(
                "7/final.mp4",
                "upload-2",
                List.of(
                        UploadDto.CompletedPart.builder().partNumber(1).eTag("").build(),
                        UploadDto.CompletedPart.builder().partNumber(2).eTag(null).build()
                )
        );

        ArgumentCaptor<Part[]> partsCaptor = ArgumentCaptor.forClass(Part[].class);
        verify(minioMultipartClient).completeMultipartUpload(
                eq("fileinnout-test"),
                isNull(),
                eq("7/final.mp4"),
                eq("upload-2"),
                partsCaptor.capture()
        );
        assertThat(partsCaptor.getValue()).extracting(Part::partNumber).containsExactly(1, 2);
        assertThat(partsCaptor.getValue()).extracting(Part::etag).containsExactly("srv-etag-1", "srv-etag-2");
    }

    @Test
    void sumMultipartUploadedBytesAndAbortDelegateToMultipartClient() throws Exception {
        when(minioProperties.getBucket_cloud()).thenReturn("fileinnout-test");
        Part part1 = mock(Part.class);
        Part part2 = mock(Part.class);
        when(part1.partSize()).thenReturn(80L);
        when(part2.partSize()).thenReturn(40L);
        when(minioMultipartClient.listAllParts("fileinnout-test", null, "7/final.mp4", "upload-3"))
                .thenReturn(List.of(part1, part2));

        long uploadedBytes = storageService.sumMultipartUploadedBytes("7/final.mp4", "upload-3");
        storageService.abortMultipartUpload("7/final.mp4", "upload-3");

        assertThat(uploadedBytes).isEqualTo(120L);
        verify(minioMultipartClient).abortMultipartUpload("fileinnout-test", null, "7/final.mp4", "upload-3");
    }

    @Test
    void uploadEncryptedStreamPartStreamsExactEncryptedBytesToInternalPresignedUrl() throws Exception {
        byte[] plaintext = new byte[2500];
        new SecureRandom().nextBytes(plaintext);
        byte[] dek = new byte[VaultChunkCrypto.AES_KEY_BYTES];
        byte[] noncePrefix = new byte[VaultChunkCrypto.NONCE_PREFIX_BYTES];
        new SecureRandom().nextBytes(dek);
        new SecureRandom().nextBytes(noncePrefix);

        long expectedCipherLen = VaultChunkCrypto.encryptedPartSize(plaintext.length, 1024, true);
        AtomicReference<byte[]> receivedCipherRef = new AtomicReference<>();
        AtomicLong receivedContentLength = new AtomicLong(-1L);
        AtomicReference<String> receivedQuery = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/minio-upload", exchange -> {
            receivedQuery.set(exchange.getRequestURI().getQuery());
            String contentLengthHeader = exchange.getRequestHeaders().getFirst("Content-Length");
            receivedContentLength.set(contentLengthHeader == null ? -1L : Long.parseLong(contentLengthHeader));
            try (InputStream body = exchange.getRequestBody()) {
                receivedCipherRef.set(body.readAllBytes());
            }
            exchange.getResponseHeaders().add("ETag", "\"stream-etag-1\"");
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            when(minioProperties.getBucket_cloud()).thenReturn("fileinnout-test");
            when(minioProperties.getPresignedUrlExpirySeconds()).thenReturn(1800);
            when(minioClient.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class)))
                    .thenReturn("http://127.0.0.1:" + port + "/minio-upload?uploadId=mp-stream&partNumber=2");

            try (InputStream encStream = VaultChunkCrypto.openPartEncryptingStream(
                    new ByteArrayInputStream(plaintext),
                    plaintext.length,
                    4,
                    true,
                    dek,
                    noncePrefix,
                    1024,
                    VaultChunkCrypto.STREAM_KIND_FILE
            )) {
                String eTag = storageService.uploadEncryptedStreamPart(
                        "7/vault/enc.enc",
                        "mp-stream",
                        2,
                        encStream,
                        expectedCipherLen
                );
                assertThat(eTag).isEqualTo("\"stream-etag-1\"");
            }

            assertThat(receivedQuery.get()).isEqualTo("uploadId=mp-stream&partNumber=2");
            assertThat(receivedContentLength.get()).isEqualTo(expectedCipherLen);
            assertThat(receivedCipherRef.get()).hasSize((int) expectedCipherLen);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void uploadEncryptedStreamPartHandlesSinglePartPutWithoutUploadId() throws Exception {
        byte[] plaintext = "vault-single-part".getBytes();
        byte[] dek = new byte[VaultChunkCrypto.AES_KEY_BYTES];
        byte[] noncePrefix = new byte[VaultChunkCrypto.NONCE_PREFIX_BYTES];
        long expectedCipherLen = VaultChunkCrypto.encryptedPartSize(plaintext.length, 1024, true);

        AtomicReference<byte[]> receivedCipherRef = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/minio-single", exchange -> {
            try (InputStream body = exchange.getRequestBody()) {
                receivedCipherRef.set(body.readAllBytes());
            }
            exchange.getResponseHeaders().add("ETag", "\"single-etag\"");
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            when(minioProperties.getBucket_cloud()).thenReturn("fileinnout-test");
            when(minioProperties.getPresignedUrlExpirySeconds()).thenReturn(1800);
            when(minioClient.getPresignedObjectUrl(any(GetPresignedObjectUrlArgs.class)))
                    .thenReturn("http://127.0.0.1:" + port + "/minio-single");

            try (InputStream encStream = VaultChunkCrypto.openPartEncryptingStream(
                    new ByteArrayInputStream(plaintext),
                    plaintext.length,
                    0,
                    true,
                    dek,
                    noncePrefix,
                    1024,
                    VaultChunkCrypto.STREAM_KIND_FILE
            )) {
                String eTag = storageService.uploadEncryptedStreamPart(
                        "7/vault/single.enc",
                        null,
                        1,
                        encStream,
                        expectedCipherLen
                );
                assertThat(eTag).isEqualTo("\"single-etag\"");
            }

            try (InputStream dec = VaultChunkCrypto.openDecryptingStream(
                    new ByteArrayInputStream(receivedCipherRef.get()),
                    dek,
                    noncePrefix,
                    1024,
                    plaintext.length,
                    VaultChunkCrypto.STREAM_KIND_FILE
            );
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                dec.transferTo(out);
                assertThat(out.toByteArray()).isEqualTo(plaintext);
            }
        } finally {
            server.stop(0);
        }
    }
}