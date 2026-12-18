package com.team262.moviematch;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;

@TestPropertySource(properties = "app.avatar.bucket=test-avatars")
public abstract class AvatarS3TestSupport {
    @MockitoBean protected S3Client s3;
    @MockitoBean protected S3Presigner presigner;

    @BeforeEach
    void stubSignedUrls() {
        when(presigner.presignGetObject(any(GetObjectPresignRequest.class))).thenAnswer(call -> {
            GetObjectPresignRequest request = call.getArgument(0);
            PresignedGetObjectRequest signed = mock(PresignedGetObjectRequest.class);
            when(signed.url()).thenReturn(URI.create("https://test-avatars.s3.amazonaws.com/"
                    + request.getObjectRequest().key() + "?signature=test").toURL());
            return signed;
        });
    }
}
