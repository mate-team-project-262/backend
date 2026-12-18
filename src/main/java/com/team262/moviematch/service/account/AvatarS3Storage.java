package com.team262.moviematch.service.account;

import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

@Component
@Slf4j
public class AvatarS3Storage {
    private final S3Client client;
    private final S3Presigner presigner;
    private final String bucket;
    private final Duration urlTtl;

    public AvatarS3Storage(@Lazy S3Client client, @Lazy S3Presigner presigner,
            @Value("${app.avatar.bucket}") String bucket,
            @Value("${app.avatar.url-ttl}") Duration urlTtl) {
        if (urlTtl.compareTo(Duration.ofSeconds(1)) < 0 || urlTtl.compareTo(Duration.ofDays(7)) > 0) {
            throw new IllegalArgumentException("Avatar URL TTL must be between 1 second and 7 days");
        }
        this.client = client;
        this.presigner = presigner;
        this.bucket = bucket;
        this.urlTtl = urlTtl;
    }

    public void upload(String key, String contentType, byte[] bytes) {
        requireBucket();
        try {
            client.putObject(PutObjectRequest.builder().bucket(bucket).key(key)
                    .contentType(contentType).cacheControl("private, max-age=3600")
                    .build(), RequestBody.fromBytes(bytes));
        } catch (SdkException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Avatar storage is unavailable");
        }
    }

    public String url(String key) {
        requireBucket();
        try {
            return presigner.presignGetObject(GetObjectPresignRequest.builder()
                    .signatureDuration(urlTtl)
                    .getObjectRequest(GetObjectRequest.builder().bucket(bucket).key(key).build())
                    .build()).url().toExternalForm();
        } catch (SdkException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Avatar storage is unavailable");
        }
    }

    public void delete(String key) {
        try {
            requireBucket();
            client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
        } catch (RuntimeException exception) {
            // SDK exception messages can contain request details; log only the key and error type.
            log.warn("Could not delete avatar object key={} error={}", key,
                    exception.getClass().getSimpleName());
        }
    }

    private void requireBucket() {
        if (bucket.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Avatar storage is unavailable");
        }
    }
}
