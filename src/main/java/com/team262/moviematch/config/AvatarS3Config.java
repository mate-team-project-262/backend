package com.team262.moviematch.config;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

@Configuration
public class AvatarS3Config {
    @Bean
    @Lazy
    S3Client avatarS3Client(@Value("${app.avatar.region}") String region) {
        return S3Client.builder().region(Region.of(region))
                .overrideConfiguration(builder -> builder.apiCallTimeout(Duration.ofSeconds(30))
                        .apiCallAttemptTimeout(Duration.ofSeconds(10)))
                .build();
    }

    @Bean
    @Lazy
    S3Presigner avatarS3Presigner(@Value("${app.avatar.region}") String region) {
        return S3Presigner.builder().region(Region.of(region)).build();
    }
}
