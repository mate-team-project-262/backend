# Room deck preparation

The background catalog importer uses the configured title source to populate
MySQL. The production source is TMDB. The importer alternates between broad
and searches capped at 90 minutes, and advances through the pages for movies and TV
series. Each run requests up to one page per type, with at most 40 candidates
in total, and skips detail requests for already verified titles. Catalog entries are unique by `(tmdb_id, media_type)`.

The importer records the TMDB vote count. Existing entries keep their IDs and
can qualify for new decks after the importer verifies their vote count.
Existing room decks and history retain their title references.

## Start a game

`POST /rooms/{code}/start` checks the host and claims a build attempt. It
selects 20 unique titles from MySQL in random order using the room's content
type, genres and maximum duration. Candidates need a title, overview, poster
and at least 100 TMDB votes. With multiple selected genres, any one match is
sufficient. When a maximum duration is set, the runtime must be known,
positive and within the limit. For TV series, the runtime is per episode.

The backend saves the chosen order for all participants and moves the room to
VOTING. Start makes no TMDB request. If fewer than 20 titles qualify, the API
returns `409 NOT_ENOUGH_TITLES`. The room remains in LOBBY and no partial deck
is saved. The host can create a new room with broader filters.

A build attempt expires after two minutes. `GET /rooms/{code}` reports an
expired build as FAILED, and the host can retry. The expired start request
returns `409 START_FAILED` if the server can still respond.

## Configuration and verification

`TITLE_CATALOG_IMPORT_CRON` defaults to `0 * * * * *` and accepts `-` to
disable the importer. Populate the catalog and verify representative room
filters before routing users to the local-catalog start flow.

Run `mvn clean verify` with Docker for the unit and MySQL integration tests.
