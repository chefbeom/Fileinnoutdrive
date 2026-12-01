package com.example.WaffleBear.config;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.Locale;

@Component
@ConfigurationProperties(prefix = "minio")
@Setter
@NoArgsConstructor
public class MinioProperties {
    private static final String DEFAULT_PROVIDER = "minio";

    private String provider;
    private String endpoint;
    private String publicEndpoint;
    private String accessKey;
    private String secretKey;
    private String bucketCloud;
    private String bucketWork;
    @Getter
    private String region;

    private String s3Endpoint;
    private String s3PublicEndpoint;
    private String s3AccessKey;
    private String s3SecretKey;
    private String s3BucketCloud;
    private String s3BucketWork;
    private String s3Region;

    @Getter
    private int presignedUrlExpirySeconds = 6000;

    public String getProvider() {
        return normalizeProvider(provider);
    }

    public String getEndpoint() {
        if (isS3Provider()) {
            return firstNonBlank(s3Endpoint, endpoint);
        }
        return endpoint;
    }

    public String getPublicEndpoint() {
        if (isS3Provider()) {
            return firstNonBlank(s3PublicEndpoint, publicEndpoint, s3Endpoint, endpoint);
        }
        return firstNonBlank(publicEndpoint, endpoint);
    }

    public String getAccessKey() {
        if (isS3Provider()) {
            return firstNonBlank(s3AccessKey, accessKey);
        }
        return accessKey;
    }

    public String getSecretKey() {
        if (isS3Provider()) {
            return firstNonBlank(s3SecretKey, secretKey);
        }
        return secretKey;
    }

    public String getBucketCloud() {
        if (isS3Provider()) {
            return firstNonBlank(s3BucketCloud, bucketCloud);
        }
        return bucketCloud;
    }

    public String getBucketWork() {
        if (isS3Provider()) {
            return firstNonBlank(s3BucketWork, s3BucketCloud, bucketWork, bucketCloud);
        }
        return firstNonBlank(bucketWork, bucketCloud);
    }

    public boolean isS3Provider() {
        return "s3".equals(getProvider());
    }

    private String normalizeProvider(String rawProvider) {
        if (rawProvider == null || rawProvider.isBlank()) {
            return DEFAULT_PROVIDER;
        }
        return rawProvider.trim().toLowerCase(Locale.ROOT);
    }

    private String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }
}
