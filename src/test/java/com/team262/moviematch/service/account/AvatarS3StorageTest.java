package com.team262.moviematch.service.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

class AvatarS3StorageTest {
    @Test
    void signsBrowserUsableGetWithConfiguredLifetimeWithoutNetwork() {
        try (S3Presigner presigner = S3Presigner.builder().region(Region.EU_CENTRAL_1)
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create("test-access", "test-secret"))).build()) {
            AvatarS3Storage storage = new AvatarS3Storage(mock(S3Client.class), presigner,
                    "test-avatars", Duration.ofMinutes(5));
            String url = storage.url("avatars/7/new-image");
            assertThat(url).startsWith("https://test-avatars.s3.eu-central-1.amazonaws.com/avatars/7/new-image?")
                    .contains("X-Amz-Expires=300", "X-Amz-SignedHeaders=host", "X-Amz-Signature=");
        }
    }

    @Test
    void rejectsUnsupportedLifetime() {
        for (Duration ttl : new Duration[]{Duration.ZERO, Duration.ofMillis(500), Duration.ofDays(8)}) {
            assertThatThrownBy(() -> new AvatarS3Storage(mock(S3Client.class), mock(S3Presigner.class),
                    "test-avatars", ttl)).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
