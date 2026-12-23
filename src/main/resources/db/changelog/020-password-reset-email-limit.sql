--liquibase formatted sql
--changeset team262:020-password-reset-email-limit
CREATE TABLE password_reset_email_limits (
    email VARCHAR(254) PRIMARY KEY,
    next_allowed_at TIMESTAMP(6) NOT NULL,
    INDEX idx_reset_email_expiry (next_allowed_at)
);
--rollback DROP TABLE password_reset_email_limits;
