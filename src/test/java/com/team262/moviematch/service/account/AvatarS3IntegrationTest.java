package com.team262.moviematch.service.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.team262.moviematch.AvatarS3TestSupport;
import com.team262.moviematch.MySqlTestConfiguration;
import com.team262.moviematch.dto.account.DeleteAccountRequest;
import com.team262.moviematch.model.User;
import com.team262.moviematch.repository.UserAvatarRepository;
import com.team262.moviematch.repository.UserRepository;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

@SpringBootTest(properties = {"title.source=stub", "title.catalog-import-cron=-",
        "room.retention-cron=-", "room.deck-build-recovery-cron=-"})
@Import(MySqlTestConfiguration.class)
class AvatarS3IntegrationTest extends AvatarS3TestSupport {
    @Autowired AccountAvatarService avatars;
    @Autowired AccountDeletionService deletion;
    @Autowired UserRepository users;
    @Autowired UserAvatarRepository records;
    @Autowired TransactionTemplate transactions;
    @Autowired PasswordEncoder passwords;
    @Autowired JdbcTemplate jdbc;

    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};

    @Test
    void freshSchemaStoresKeysAndReplacementDeletesOnlyAfterCommit() {
        assertThat(jdbc.queryForList("SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_avatars'", String.class))
                .contains("object_key").doesNotContain("image_bytes");
        User user = account();
        avatars.upload(user, image());
        String first = key(user);
        verify(s3).putObject(argThat((PutObjectRequest request) ->
                request.key().equals(first) && request.bucket().equals("test-avatars")
                        && request.contentType().equals("image/png")), any(RequestBody.class));
        String second = transactions.execute(status -> {
            avatars.upload(user, image());
            verify(s3, never()).deleteObject(any(DeleteObjectRequest.class));
            return key(user);
        });
        assertThat(second).isNotEqualTo(first);
        verify(s3).deleteObject(DeleteObjectRequest.builder().bucket("test-avatars").key(first).build());
        String url = avatars.url(users.findById(user.getId()).orElseThrow());
        assertThat(url).startsWith("https://").contains(second);
        verify(presigner, times(3)).presignGetObject(argThat((GetObjectPresignRequest request) ->
                request.signatureDuration().equals(Duration.ofHours(1))));
        avatars.delete(user);
        assertThat(records.findById(user.getId())).isEmpty();
        assertThat(avatars.url(users.findById(user.getId()).orElseThrow())).isNull();
        verify(s3).deleteObject(DeleteObjectRequest.builder().bucket("test-avatars").key(second).build());
    }

    @Test
    void uploadFailurePreservesPreviousAvatar() {
        User user = account();
        avatars.upload(user, image());
        String old = key(user);
        Long version = users.findById(user.getId()).orElseThrow().getAvatarVersion();
        when(s3.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenThrow(S3Exception.builder().statusCode(503).message("unavailable").build());
        assertThatThrownBy(() -> avatars.upload(user, image())).isInstanceOf(RuntimeException.class);
        assertThat(key(user)).isEqualTo(old);
        assertThat(users.findById(user.getId()).orElseThrow().getAvatarVersion()).isEqualTo(version);
        verify(s3, never()).deleteObject(argThat((DeleteObjectRequest request) -> request.key().equals(old)));
    }

    @Test
    void databaseRollbackDeletesNewObjectAndPreservesOldOne() {
        User user = account();
        avatars.upload(user, image());
        String old = key(user);
        String rolledBack = transactions.execute(status -> {
            avatars.upload(user, image());
            records.flush();
            String uploaded = key(user);
            status.setRollbackOnly();
            return uploaded;
        });
        assertThat(key(user)).isEqualTo(old);
        verify(s3).deleteObject(DeleteObjectRequest.builder().bucket("test-avatars").key(rolledBack).build());
        verify(s3, never()).deleteObject(argThat((DeleteObjectRequest request) -> request.key().equals(old)));
        transactions.executeWithoutResult(status -> {
            avatars.delete(user);
            status.setRollbackOnly();
        });
        assertThat(key(user)).isEqualTo(old);
        verify(s3, never()).deleteObject(argThat((DeleteObjectRequest request) -> request.key().equals(old)));
    }

    @Test
    void deletionFailureDoesNotUndoCommittedReplacement() {
        User user = account();
        avatars.upload(user, image());
        String old = key(user);
        when(s3.deleteObject(any(DeleteObjectRequest.class))).thenThrow(
                S3Exception.builder().statusCode(503).message("unavailable").build());
        avatars.upload(user, image());
        assertThat(key(user)).isNotEqualTo(old);
    }

    @Test
    void accountDeletionCleansAvatarOnlyOnCommit() {
        User user = account();
        avatars.upload(user, image());
        String key = key(user);
        transactions.executeWithoutResult(status -> {
            deletion.deleteAccount(user.getId(), new DeleteAccountRequest("password123"));
            verify(s3, never()).deleteObject(any(DeleteObjectRequest.class));
            status.setRollbackOnly();
        });
        assertThat(key(user)).isEqualTo(key);
        deletion.deleteAccount(user.getId(), new DeleteAccountRequest("password123"));
        assertThat(users.findById(user.getId())).isEmpty();
        assertThat(records.findById(user.getId())).isEmpty();
        verify(s3).deleteObject(DeleteObjectRequest.builder().bucket("test-avatars").key(key).build());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void concurrentReplacementAndDeletionSerializeOnUserLock(boolean remove) throws Exception {
        User user = account();
        avatars.upload(user, image());
        String old = key(user);
        CountDownLatch uploaded = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var replace = pool.submit(() -> transactions.execute(status -> {
                avatars.upload(user, image());
                String current = key(user);
                uploaded.countDown();
                await(release);
                return current;
            }));
            assertThat(uploaded.await(10, TimeUnit.SECONDS)).isTrue();
            CountDownLatch deleting = new CountDownLatch(1);
            var delete = pool.submit(() -> {
                deleting.countDown();
                if (remove) {
                    avatars.delete(user);
                    return null;
                }
                avatars.upload(user, image());
                return key(user);
            });
            assertThat(deleting.await(10, TimeUnit.SECONDS)).isTrue();
            // The replacement transaction is still open; deletion cannot finish yet.
            assertThatThrownBy(() -> delete.get(200, TimeUnit.MILLISECONDS))
                    .isInstanceOf(java.util.concurrent.TimeoutException.class);
            release.countDown();
            String replaced = replace.get(10, TimeUnit.SECONDS);
            String finalKey = delete.get(10, TimeUnit.SECONDS);
            if (remove) {
                assertThat(records.findById(user.getId())).isEmpty();
            } else {
                assertThat(key(user)).isEqualTo(finalKey).isNotEqualTo(replaced);
            }
            verify(s3).deleteObject(DeleteObjectRequest.builder().bucket("test-avatars").key(old).build());
            verify(s3).deleteObject(DeleteObjectRequest.builder().bucket("test-avatars").key(replaced).build());
        } finally {
            release.countDown();
        }
    }

    private User account() {
        String id = UUID.randomUUID().toString().substring(0, 12);
        return users.saveAndFlush(new User(id + "@example.com", passwords.encode("password123"), id));
    }

    private String key(User user) {
        return records.findById(user.getId()).orElseThrow().getObjectKey();
    }

    private MockMultipartFile image() {
        return new MockMultipartFile("file", "avatar.png", "image/png", PNG);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for test transaction");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }
}
