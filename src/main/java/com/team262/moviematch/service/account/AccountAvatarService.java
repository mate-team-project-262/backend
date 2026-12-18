package com.team262.moviematch.service.account;

import com.team262.moviematch.dto.account.UserResponse;
import com.team262.moviematch.dto.error.FieldErrorResponse;
import com.team262.moviematch.exception.ex.RequestValidationException;
import com.team262.moviematch.model.User;
import com.team262.moviematch.model.UserAvatar;
import com.team262.moviematch.repository.UserAvatarRepository;
import com.team262.moviematch.repository.UserRepository;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
@Slf4j
public class AccountAvatarService {
    private static final long MAX_BYTES = 2L * 1024 * 1024;
    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
    private final UserAvatarRepository avatars;
    private final UserRepository users;
    private final AvatarS3Storage storage;

    @Transactional
    public UserResponse upload(User account, MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > MAX_BYTES) {
            throw invalidFile("Choose an image up to 2 MB");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException exception) {
            throw invalidFile("Could not read the image");
        }
        String contentType = detectType(bytes);
        if (contentType == null || !contentType.equals(file.getContentType())) {
            throw invalidFile("Use a JPG, PNG or WebP image");
        }
        User user = users.findLockedById(account.getId()).orElseThrow();
        UserAvatar avatar = avatars.findById(user.getId()).orElse(null);
        String oldKey = avatar == null ? null : avatar.getObjectKey();
        String newKey = "avatars/" + user.getId() + "/" + UUID.randomUUID();
        // Register before PUT: even a failed/timed-out request may have reached S3.
        cleanupAfterTransaction(oldKey, newKey);
        storage.upload(newKey, contentType, bytes);
        if (avatar == null) {
            avatars.save(new UserAvatar(user.getId(), contentType, newKey));
        } else {
            avatar.replace(contentType, newKey);
        }
        long now = System.currentTimeMillis();
        user.changeAvatarVersion(user.getAvatarVersion() == null ? now
                : Math.max(now, user.getAvatarVersion() + 1));
        return UserResponse.from(user, storage.url(newKey));
    }

    @Transactional
    public void delete(User user) {
        User managed = users.findLockedById(user.getId()).orElseThrow();
        avatars.findById(managed.getId()).ifPresent(avatar -> {
            cleanupAfterTransaction(avatar.getObjectKey(), null);
            avatars.delete(avatar);
        });
        managed.changeAvatarVersion(null);
    }

    @Transactional(readOnly = true)
    public String get(User user) {
        return requiredUrl(user, () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Avatar not found"));
    }

    @Transactional(readOnly = true)
    public String requiredUrl(User user, java.util.function.Supplier<? extends RuntimeException> notFound) {
        if (user == null || user.getAvatarVersion() == null) {
            throw notFound.get();
        }
        return storage.url(avatars.findById(user.getId()).orElseThrow(notFound).getObjectKey());
    }

    @Transactional(readOnly = true)
    public String url(User user) {
        if (user == null || user.getAvatarVersion() == null) {
            return null;
        }
        return avatars.findById(user.getId()).map(avatar -> {
            try {
                return storage.url(avatar.getObjectKey());
            } catch (ResponseStatusException exception) {
                log.warn("Could not sign avatar URL for user {}", user.getId());
                return null;
            }
        }).orElse(null);
    }

    private void cleanupAfterTransaction(String oldKey, String newKey) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED && oldKey != null) {
                    storage.delete(oldKey);
                } else if (status == STATUS_ROLLED_BACK && newKey != null) {
                    storage.delete(newKey);
                }
            }
        });
    }

    private static RequestValidationException invalidFile(String message) {
        return new RequestValidationException(List.of(new FieldErrorResponse("file", message)));
    }

    private static String detectType(byte[] bytes) {
        if (startsWith(bytes, PNG)) {
            return "image/png";
        }
        if (bytes.length >= 3 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8
                && (bytes[2] & 0xff) == 0xff) {
            return "image/jpeg";
        }
        if (bytes.length >= 12 && ascii(bytes, 0, "RIFF") && ascii(bytes, 8, "WEBP")) {
            return "image/webp";
        }
        return null;
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (bytes[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean ascii(byte[] bytes, int offset, String value) {
        for (int i = 0; i < value.length(); i++) {
            if (bytes[offset + i] != value.charAt(i)) {
                return false;
            }
        }
        return true;
    }
}
