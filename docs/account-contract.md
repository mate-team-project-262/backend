# Account API

Proposed implementation contract. Sign in uses the unique display name shown in the design.

- Email: trimmed, lowercase, valid address, maximum 254 characters.
- Display name: 3–20 characters after trimming, unique ignoring case.
- Password: 8–72 characters, includes a letter and a number; never trimmed.
- GET /auth/csrf: returns token and headerName. Send the token in that header for
  every state-changing request under /auth and /me (POST, PUT, PATCH and DELETE),
  with credentials included.
- POST /auth/register: {email, displayName, password}; 201 with {id, email, displayName, avatarUrl}
  and a session cookie.
- POST /auth/login: {displayName, password}; 200 with public user data and a session cookie.
- POST /auth/forgot-password: {email}; 202 with a generic message for known and unknown
  addresses. Requires a CSRF token and cookie from GET /auth/csrf. A new request
  replaces the previous reset link for that account.
- GET /auth/reset-password/check?token=...: 204 for a valid link, 400
  RESET_TOKEN_INVALID otherwise. The link is not consumed.
- POST /auth/reset-password: {token, newPassword}; 204. Requires CSRF but no account
  session or current password. The link expires after 20 minutes and is usable once.
  On success all account sessions become invalid; sign in using the new password.
  Active participant tokens remain valid independently.
- POST /auth/logout: 204; invalidates session.
- GET /me: 200 with {id, email, displayName, avatarUrl}, or 401.
- PATCH /me: updates displayName and/or email. Changing the email requires
  currentPassword. Returns the updated public user data.
- PUT /me/password: {currentPassword, newPassword}; 204, saves the new password
  and invalidates the current account session.
- PUT /me/avatar: multipart/form-data with field `file` (JPG, PNG or WebP, at most
  2 MiB); 200 with the updated GET /me response. Requires account session and CSRF.
- `avatarUrl` is an absolute presigned HTTPS S3 GET URL, or null when there is no
  avatar. Assign it directly to `<img src>` without an API prefix, cookies or
  backend authorization headers. Each upload uses a new object key.
- GET /me/avatar/image: compatibility endpoint; requires the account session and
  returns 302 with `Location` pointing to S3 and `Cache-Control: no-store`.
- DELETE /me/avatar: 204, removes the image. Requires account session and CSRF.
  Invalid images return 400 VALIDATION_ERROR with fieldErrors.file. The backend
  accepts multipart requests up to 3 MiB and applies a 2 MiB image limit; set
  the reverse proxy request-body limit to at least 3 MiB.
- DELETE /me: {currentPassword}; 204, permanently deletes the account and
  invalidates the current account session. Active participants become guests;
  shared finished-session archives remain available to other accounts.
- POST /me/participants/link: X-Participant-Token identifies the active guest.
  Requires account authentication and CSRF. Returns 204.

Session inactivity timeout: 24 hours. Cookie is HttpOnly, SameSite=Lax, Secure
in HTTPS deployments. Allowed frontend origins must be configured explicitly.
Refresh CSRF via GET /auth/csrf after registration, login, or logout.

Guest game endpoints continue using X-Participant-Token. Linking is explicit;
email, name, or a caller-supplied user ID never establish ownership.
The participant may be linked during the game or on the results screen while its
24-hour participant token is valid. Leaving first revokes that token and skips saving personal history.

GET /rooms/{code} and GET /rooms/{code}/progress include `participants[].avatarUrl`.
It is null until the participant is linked to an account with an avatar. Both
return an absolute presigned S3 URL for the current avatar. The JSON requests
still require `X-Participant-Token`; the image request itself needs no header.
The legacy GET /rooms/{code}/participants/{participantId}/avatar endpoint keeps
its room membership checks and returns 302 to S3 (no-store).

Errors use {code, message, fieldErrors}. Duplicate email: 409 EMAIL_TAKEN.
Wrong name/password: 401 INVALID_CREDENTIALS with the same message.
Missing account session: 401 AUTHENTICATION_REQUIRED. Invalid CSRF: 403.
Credentials are checked by Spring Security's DaoAuthenticationProvider.

GET /me/history summaries include winnerTitles with likesCount, previewTitles
(the first three cards), totalCards and title genres. GET /me/history/{sessionId}
returns all cards with their genres and reactions. Each participant has an
`avatarUrl`, or null for guests and accounts without an avatar. It is the current
avatar's presigned S3 URL, not a historical snapshot. The legacy
GET /me/history/{sessionId}/participants/{participantId}/avatar endpoint keeps
its session ownership checks (404 for outsiders) and returns 302 to S3 (no-store).
GET /me/movie-identity includes `favoriteActors[].profileUrl`: a full TMDB w185
image URL or null when the actor has no photo or the stored title predates photo
metadata. New TMDB title details save actor IDs and photo paths without extra API calls.

Reset links are sent to the registered email via SMTP and include the current
sign-in name. Configure FRONTEND_URL (HTTPS in production), MAIL_HOST, MAIL_PORT,
MAIL_USERNAME, MAIL_PASSWORD, MAIL_FROM, MAIL_SMTP_AUTH, MAIL_STARTTLS_ENABLED and
MAIL_SSL_ENABLED. Do not log reset links, tokens, or SMTP credentials. The
application does not provision a mail server.

Forgot-password is limited to one request per email per minute and additionally
per IP. Check and reset endpoints are limited per IP. A 429 TOO_MANY_REQUESTS
includes Retry-After in seconds. Limits are held in memory of one application
instance and reset on restart; deployments with multiple instances require a
shared rate limit store. The frontend should remove the token from the address bar and avoid
sending it to analytics. The reverse proxy must omit token query parameters
from access logs. Ordinary password change, email update, and account deletion
cancel outstanding reset links.

Social login and recommendations are separate follow-up features.

## Avatar URL lifetime and refresh

Private S3 + presigned GET is the current development decision; CloudFront is
not integrated. The default URL lifetime is one hour (`AVATAR_URL_TTL=1h`), still
to be agreed with the frontend. Temporary AWS credentials can expire sooner
than the requested URL TTL. URLs are generated when API responses are read and
are never stored in MySQL. They are bearer links: anyone holding a still-valid
link can load the image, even after signing out. Do not log or persist them in
analytics. S3 objects allow private browser caching for one hour; already cached
images may remain visible after deletion or sign-out.

When an image fails to load, re-fetch its containing JSON using the normal
backend authentication, replace `src` with the returned `avatarUrl`, and retry
once. Use GET /me or /me/movie-identity for the account/profile,
GET /rooms/{code} or /rooms/{code}/progress for a room, and
GET /me/history/{sessionId} for history. Null means show the placeholder.
Do not continuously retry `onerror`, because network failures or deletion can
also cause it. Re-fetch on returning to a long-lived screen; do not assume the
link always lasts the full configured hour.

## Avatar storage configuration and deployment

- `AVATAR_S3_BUCKET`: private, general-purpose S3 bucket. No real default; empty
  allows application startup but avatar storage operations require configuration.
- `AVATAR_S3_REGION`: bucket region (development default `us-east-1`; set the real
  value before deployment).
- `AVATAR_URL_TTL`: Spring duration, default `1h`; allowed range 1 second–7 days.
- Credentials use the AWS SDK v2 default provider chain, including IAM roles,
  local AWS profiles, or `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY` and optional
  `AWS_SESSION_TOKEN`. No credentials are stored in application configuration.
  In Docker, explicitly supply credentials or use the deployment's role; host
  AWS profiles are not automatically available inside containers.

Grant the runtime role s3:PutObject, s3:GetObject and s3:DeleteObject on
`arn:aws:s3:::<bucket>/avatars/*`; keep public access blocked. Set bucket lifecycle
rules for noncurrent versions if versioning is enabled: ordinary DeleteObject
creates a delete marker and does not purge old versions. SSE-KMS, if chosen by
infrastructure, also requires the appropriate KMS permissions.

Changeset 019 removes image bytes and adds the object key; previous changesets
are preserved. Deploy against the agreed clean database. There is no legacy byte
migration and no application command that drops the database.

Upload succeeds before the key is saved. Replacements, avatar deletion and
account deletion share the user's pessimistic lock. The old object is deleted
only after commit; a rolled-back upload triggers best-effort deletion of the new
key. Delete failures are logged with the key and error class, without signed
URLs or credentials. Process termination or failed cleanup can leave orphan
objects; this scope intentionally has no durable retry job or outbox.

Before release, verify real bucket/region, IAM role permissions, upload and
Content-Type, direct browser rendering, replacement/deletion, expiry and refresh
with temporary credentials. A plain cross-origin img does not require S3 CORS;
canvas or JS fetch use needs a separately agreed CORS policy. Frontend CSP must
allow the bucket's HTTPS host in img-src.

If URL signing fails while reading account, profile, room, progress or history
JSON, the response still succeeds with `avatarUrl: null`. Direct image endpoints
return a storage error (502). Upload and replacement sign the new key inside
the database transaction. If signing fails, the request returns 502, the old
avatar remains intact and rollback attempts to delete the newly uploaded object.
