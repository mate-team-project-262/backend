--liquibase formatted sql
--changeset team262:019-s3-avatars
-- Deployment requires a clean database; legacy image bytes are not migrated.
ALTER TABLE user_avatars DROP COLUMN image_bytes;
ALTER TABLE user_avatars ADD COLUMN object_key VARCHAR(128) NOT NULL;
