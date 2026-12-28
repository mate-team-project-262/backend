# Sprint 1 frontend API guide

Local backend: `http://localhost:8080`. Swagger UI: `/swagger-ui/index.html`.
Contracts: `/v3/api-docs` (JSON) and `/v3/api-docs.yaml` (YAML).
This guide describes implemented behavior rather than earlier Miro examples.

## Workflow

1. The host sends `POST /rooms` and saves `code` and **`participant.token`**.
2. The frontend builds an invitation URL `/join/{code}` on its own domain.
3. A guest enters a display name and sends `POST /rooms/{code}/join`.
   Save the guest's own token from **`currentParticipant.token`**.
4. Each user opens the [lobby stream](#lobby-event-stream) and calls `GET /rooms/{code}`
   on `ready`. Use the same **`X-Participant-Token`** for both requests. Display the
   preferences, participants and status from the GET response.

Lobby access before creating or joining a room is not supported. Do not send
`CurrentParticipant` in the request body: the server resolves it from the header.
`Authorization: Bearer` is not used. Tokens expire 24 hours after issuance;
GET does not refresh them. Never share your token. The shared participant list
contains no tokens.

## Create a room

```http
POST /rooms
Content-Type: application/json

{"displayName":"Anna","preferences":{"contentType":"MOVIES","genreIds":[28,35],"maxDurationMinutes":120}}
```

Success: `201 Created`, with the `Location: /rooms/{code}` header.

```json
{
  "code": "K7M2QX", "status": "LOBBY",
  "preferences": {"contentType": "MOVIES", "genreIds": [28,35], "maxDurationMinutes": 120},
  "participant": {
    "id": 1, "displayName": "Anna", "host": true,
    "token": "3f2b8c1e-5a4d-4e7b-9c2a-1d6f0b7e8a90"
  }
}
```

`displayName` is required, non-blank and 3-20 characters long. Omit `preferences`
or send `null` to use `MOVIES`, `genreIds: []` and `maxDurationMinutes: null`.
If preferences are supplied, `contentType` is required: `MOVIES` or `TV_SERIES`.
Omitted, `null` or empty genres mean any genre. Null elements are rejected,
duplicates are removed and order is not guaranteed. Genre names are not returned.
Duration accepts **any integer from 30 through 150 inclusive, or null**;
omitting it also means no limit. The 90/120/150 buttons are UI choices, not an API enum.

## Join a room

```http
POST /rooms/K7M2QX/join
Content-Type: application/json

{"displayName":"Egor"}
```

Success: `201 Created`.

```json
{
  "code": "K7M2QX", "status": "LOBBY",
  "currentParticipant": {
    "id": 2, "displayName": "Egor", "host": false,
    "token": "7c1487a2-c472-4482-b426-e361409028e7"
  }
}
```

The room must exist, be in `LOBBY` status and have fewer than 5 participants,
including the host. The display name must be available in that room,
case-insensitively (`Anna` and `anna` conflict). Joining does not restore a previous
session: retrying with a taken name returns `NAME_TAKEN`.

## Get the lobby

```http
GET /rooms/K7M2QX
X-Participant-Token: 7c1487a2-c472-4482-b426-e361409028e7
```

Success: `200 OK`.

```json
{
  "code": "K7M2QX", "status": "LOBBY",
  "deckBuildStatus": "IDLE",
  "deckBuildError": null,
  "preferences": {"contentType": "MOVIES", "genreIds": [28,35], "maxDurationMinutes": 120},
  "participantCount": 2, "maxParticipants": 5,
  "participants": [
    {"id": 1, "displayName": "Anna", "host": true},
    {"id": 2, "displayName": "Egor", "host": false}
  ]
}
```

Participants are ordered by ID. `participantCount` includes the host. Room codes
are case-insensitive. Room details omit `roomId`, participant tokens and token
issuance timestamps.

| Room status | `deckBuildStatus` | Client behavior |
| --- | --- | --- |
| `LOBBY` | `IDLE` | Show the lobby |
| `LOBBY` | `BUILDING` | Show Waiting while the deck is prepared |
| `LOBBY` | `FAILED` | Show the lobby and let the host retry Start |
| `VOTING` | `READY` | Open voting |
| `FINISHED` | `READY` | Open results |

GET reports `FAILED` as soon as a build reaches its deadline, even if the
recovery job has yet to run. `deckBuildError` is always present and is `null`
when the deck is not `FAILED`. On failure it contains one of:

- `NOT_ENOUGH_TITLES`: fewer than 20 local titles match the room preferences.
- `TIMEOUT`: the attempt expired (or its build metadata is incomplete).
- `START_FAILED`: another preparation failure or a legacy failure without a reason.

The reason is persisted, cleared on retry or success, and available to all room
participants after refresh. Only the host should see the error message and retry
controls. The HTTP error codes from POST /start are unchanged.

## Start the game

Send `POST /rooms/{code}/start` with the host's `X-Participant-Token` and an empty
body. A successful request returns `200 OK` with the room code, `status: VOTING`
and `deckSize: 20`. Start uses the saved room preferences to select 20 unique
local titles. Every participant receives the same saved order.

Each accepted attempt has two minutes to reach deck completion. The room stays
in `LOBBY` during preparation. The original request returns `409 START_FAILED`
if its attempt expires and the connection is still open when processing resumes.
The host may retry as soon as GET reports `FAILED`.

If fewer than 20 local titles match, Start returns `409 NOT_ENOUGH_TITLES`.
All participants stay in `LOBBY` and the backend saves no partial deck.
Show only the host this message and the **Створити нову кімнату** button.

> За цими фільтрами не вистачає карток для гри. Створи нову кімнату з ширшими фільтрами.

## Errors

Business errors and Bean Validation failures use this format:

```json
{"code":"NAME_TAKEN","message":"Name already has taken","fieldErrors":[]}
```

```json
{
  "code": "VALIDATION_ERROR", "message": "Validation failed",
  "fieldErrors": [{"field":"preferences.maxDurationMinutes","message":"must be less than or equal to 150"}]
}
```

Handle errors by HTTP status and `code`, not by `message` text.
`fieldErrors` contains request field paths; it is empty for business errors.

| Operation | HTTP | code | Cause / frontend action |
| --- | --- | --- | --- |
| Create, join | 400 | `VALIDATION_ERROR` | Check form fields and display `fieldErrors` |
| GET, leave | 401 | `INVALID_TOKEN` | Missing, blank, unknown, expired or revoked token |
| GET, leave | 403 | `WRONG_ROOM` | Token belongs to another room; use the correct room's token |
| GET, join, leave | 404 | `ROOM_NOT_FOUND` | Room does not exist; display an invitation code error |
| Join | 409 | `ROOM_NOT_JOINABLE` | The game has started or is starting |
| Join | 409 | `ROOM_FULL` | Room already has 5 participants |
| Join | 409 | `NAME_TAKEN` | Name is taken; ask for another one |
| Create, join | 400 | not provided | Malformed JSON, wrong type, unknown enum or missing body |
| Create, join | 415 | not provided | Unsupported Content-Type; send JSON |
| Create | 503 | not provided | No unique room code after 5 attempts; creation can be retried |
| All | 500 | not provided | Technical failure; for join, includes token generation retry exhaustion |

HTTP/JSON errors and technical failures use Spring's default error format:

```json
{"status":400,"error":"Bad Request","path":"/rooms"}
```

It may also include `timestamp`; `code` and `fieldErrors` are not guaranteed.
GET checks: token validity, room existence, room membership.
Join checks: room existence, status, capacity, name availability.
If multiple conditions fail, the first detected error is returned.

Do not automatically retry POST after a timeout or network error: the operation
may have succeeded while its response was lost. A repeated join creates another
participant or conflicts on the name; idempotency keys are not supported.

## Lobby event stream

Open `GET /rooms/{code}/events` with `fetch`, the existing `X-Participant-Token`
header, and `Accept: text/event-stream`. Read the response body as an SSE stream.
Send the token only in the header. A successful response is `200 text/event-stream`.

| SSE frame | Data | Frontend action |
| --- | --- | --- |
| `ready` | `{}` | Fetch `GET /rooms/{code}` for the initial state on every connection. |
| `room.changed` | `{}` | Refresh the same GET after a room change. |
| `:heartbeat` | | Ignore the comment. It keeps the connection active roughly every 15 seconds. |

The backend sends `room.changed` after a participant joins or leaves (including
host reassignment), Start enters `BUILDING`, preparation or timeout recovery
records `FAILED`, the room enters `VOTING`, or the room is deleted. Changes
are sent after commit. On deletion, connected subscribers receive a final
`room.changed` before the server closes the stream.

GET is the source of truth. Events may be coalesced or repeated, and missed
events are not replayed. On a network error or EOF, poll GET every 3 seconds
while retrying the stream with backoff. After `ready` and a successful GET, stop
polling while the stream is healthy. When GET shows `VOTING`, close the stream
with `AbortController` and switch to the existing progress flow.

Before streaming, the endpoint returns the same JSON access errors as lobby
GET. Authentication is checked first. Missing, invalid, expired and revoked
tokens return `401 INVALID_TOKEN`. With a valid token, a missing room returns
`404 ROOM_NOT_FOUND` and an existing room the participant does not belong to
returns `403 WRONG_ROOM`. Stop polling and reconnecting on these access errors.
When the last participant leaves and the room is deleted, their token is
revoked, so the GET triggered by the final event returns `401 INVALID_TOKEN`.
After an ordinary leave or token expiry, the affected participant's streams close.

For DevOps, verify that the public `/api/rooms/{code}/events` route disables proxy
buffering, forwards `X-Participant-Token`, and has a proxy read timeout above the
15-second heartbeat interval. Subscriptions are held in memory on one backend instance.

## Leaving and reconnecting

Send `POST /rooms/{code}/leave` with `X-Participant-Token` and no body.
A successful request returns `204 No Content` and removes the participant and their
votes. Clear the token after success. When the host leaves, the participant with
the smallest ID becomes host. If the host was alone, the room is deleted.
An active vote continues for the remaining participants.

To reconnect during the lobby, follow the [lobby event stream](#lobby-event-stream)
flow with the existing token within 24 hours of issue. During voting,
`GET /rooms/{code}/progress` returns `allFinished` based on the participants
who are still in the room.

Import [the S3-1 Postman collection](postman/S3-1-leave-room.postman_collection.json),
set `baseUrl` to your backend and run the requests in order with `TITLE_SOURCE=stub`.

## Round results

The round becomes `FINISHED` when every remaining participant has voted on every
card. The last vote or a participant leaving can complete the round. The final
like counts and participant count are saved at that point.

When `GET /rooms/{code}/progress` returns `allFinished: true`, call
`GET /rooms/{code}/results` with `X-Participant-Token`. It returns an object with
`totalParticipants` (the count when the round finished) and `cards` (the entire
deck, including cards with zero likes). Each card includes the display and
detail fields from the deck, plus `likesCount` and `winner`. Cards are sorted
by likes descending and then by their original deck position.

- One leader: that card has `winner: true`.
- Tied leaders: every first-place card has `winner: true`, including a tie at
  one like each. The host can spin the client-side roulette among these cards.
- All cards have zero likes: all flags are false. Show **No match this round**.

Before the round finishes the endpoint returns `409 RESULT_NOT_READY`.
Results stay the same if someone leaves after the round ends.

## Swagger and frontend connectivity

Click **Authorize**, paste the token UUID without `Bearer`, then call GET.
Create and join do not require authorization. Documentation tokens are fictitious;
use the token from your own successful POST for **Try it out**.

Swagger uses the backend's origin. The backend configures CORS globally through
`CorsConfigurationSource`. Allowed frontend origins are configured with
`FRONTEND_ORIGINS` and default to `http://localhost:5173`. Cross-origin requests
may include credentials, and the configured headers include `Content-Type`,
`X-CSRF-TOKEN` and `X-Participant-Token`.
