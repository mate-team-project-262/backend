package com.team262.moviematch.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "user_avatars")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UserAvatar {
    @Id
    @Column(name = "user_id")
    private Long userId;

    @Column(name = "content_type", nullable = false, length = 32)
    private String contentType;

    @Column(name = "object_key", nullable = false, length = 128)
    private String objectKey;

    public UserAvatar(Long userId, String contentType, String objectKey) {
        this.userId = userId;
        this.contentType = contentType;
        this.objectKey = objectKey;
    }

    public void replace(String contentType, String objectKey) {
        this.contentType = contentType;
        this.objectKey = objectKey;
    }
}
