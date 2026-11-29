package com.example.WaffleBear.config;

import com.google.common.collect.Multimap;
import io.minio.ListPartsResponse;
import io.minio.MinioAsyncClient;
import io.minio.ObjectWriteResponse;
import io.minio.messages.InitiateMultipartUploadResult;
import io.minio.messages.Part;

import java.util.ArrayList;
import java.util.List;

public class MinioMultipartClient extends MinioAsyncClient {

    public MinioMultipartClient(MinioAsyncClient client) {
        super(client);
    }

    public String createMultipartUpload(
            String bucketName,
            String region,
            String objectName,
            Multimap<String, String> headers
    ) throws Exception {
        var response = super.createMultipartUpload(bucketName, region, objectName, headers, null);
        InitiateMultipartUploadResult result = response != null ? response.result() : null;
        return result != null ? result.uploadId() : null;
    }

    public ObjectWriteResponse completeMultipartUpload(
            String bucketName,
            String region,
            String objectName,
            String uploadId,
            Part[] parts
    ) throws Exception {
        return super.completeMultipartUpload(bucketName, region, objectName, uploadId, parts, null, null);
    }

    public void abortMultipartUpload(
            String bucketName,
            String region,
            String objectName,
            String uploadId
    ) throws Exception {
        super.abortMultipartUpload(bucketName, region, objectName, uploadId, null, null);
    }

    public List<Part> listAllParts(
            String bucketName,
            String region,
            String objectName,
            String uploadId
    ) throws Exception {
        List<Part> collected = new ArrayList<>();
        Integer partNumberMarker = 0;
        while (true) {
            ListPartsResponse response = super.listParts(
                    bucketName,
                    region,
                    objectName,
                    1000,
                    partNumberMarker,
                    uploadId,
                    null,
                    null
            );
            if (response == null || response.result() == null) {
                break;
            }
            List<Part> batch = response.result().partList();
            if (batch != null && !batch.isEmpty()) {
                collected.addAll(batch);
            }
            if (!response.result().isTruncated()) {
                break;
            }
            int nextMarker = response.result().nextPartNumberMarker();
            if (nextMarker <= partNumberMarker) {
                break;
            }
            partNumberMarker = nextMarker;
        }
        return collected;
    }
}
