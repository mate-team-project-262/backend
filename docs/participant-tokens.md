# Participant token storage

Create and join return the existing UUID in the response. Room requests, analytics
and account linking resolve `X-Participant-Token` through the participant token
service. The database stores the lowercase hexadecimal SHA-256 digest in
`participants.token_hash`. Participant IDs, the 24-hour token lifetime and the
original issuance timestamps are preserved. Leaving a room still revokes the token
by deleting the participant row.

The old MySQL `utf8mb4_unicode_ci` comparison ignored ASCII UUID letter case and
trailing ASCII spaces. Java and the migration normalize these the same way before
hashing. Room and analytics requests still trim the header before lookup. The
token format remains an ASCII UUID.

## Deployment

1. Stop the old backend for the maintenance window so it cannot issue or update
   tokens during migration. Take a database backup for rollback.
2. Start the new backend with Liquibase enabled. Migration 018 backfills and
   indexes `token_hash`, makes it mandatory, then drops `participants.token`.
   Liquibase completes before the new application serves requests.
3. Reopen traffic after startup succeeds. Existing clients can keep using the
   tokens they already received until those tokens expire.

The old backend requires `participants.token` and is incompatible with the new
schema. To return to the old backend after the migration, restore the pre-migration
backup before restarting it. This restores the database to the backup point.
The original UUIDs cannot be recovered from their hashes.
