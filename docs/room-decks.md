# Room deck preparation

The background catalog importer uses the configured title source to populate
MySQL. The production source is TMDB. It alternates searches with no runtime
limit and searches capped at 90 minutes, advancing through the pages for
movies and TV series. Each run requests up to one page per type, with at most
40 candidates in total, and skips detail requests for already verified titles.
Catalog entries are unique by `(tmdb_id, media_type)`.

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

## Warm up the catalog before opening traffic

1. For a single-release rollout, use the agreed maintenance window and keep
   user traffic closed. Apply Liquibase migration `017-title-vote-count` and
   start the backend with `TITLE_SOURCE=tmdb` and the configured
   `TMDB_API_KEY`. The importer must populate the same MySQL database that
   Start reads. `TITLE_CATALOG_IMPORT_CRON` defaults to `0 * * * * *` and
   accepts `-` to disable the importer. Leave it enabled during warm-up.
   Existing rows start with `vote_count = NULL` and qualify only after the
   importer verifies their vote count.
2. Run the query below for both `MOVIES` and `TV_SERIES`. Check the default
   filters (empty genre list and no duration cap) and the commonly used UI
   genres and selections for each type, including 90, 120 and 150 minute
   caps. Use the genre IDs sent by the UI. Every checked combination must
   return **at least 20 eligible titles**.
3. With traffic still closed, create a room using representative filters
   for each content type and join as a guest. Call `POST /rooms/{code}/start`
   as host and expect `200`, `VOTING` and `deckSize: 20`. Fetch
   `GET /rooms/{code}/deck` as host and guest and compare the order of the
   20 unique cards.
4. If a count is below 20, keep traffic closed, check the importer logs and
   database configuration, allow further import runs and repeat the counts.
   Open traffic after the counts and smoke tests pass.

The query uses the same eligibility rules as Start. Set the genre list to
`''` for any genre or a comma-separated list of UI genre IDs without spaces
for an OR match. Set the duration cap to `NULL` for any duration.

```sql
SET @content_type = 'MOVIES';
SET @genre_ids = '28,35';
SET @max_duration = 90;

SELECT COUNT(*) AS eligible_titles
FROM titles t
WHERE t.media_type = @content_type
  AND t.vote_count >= 100
  AND TRIM(t.title) <> ''
  AND TRIM(t.overview) <> ''
  AND TRIM(t.poster_path) <> ''
  AND (@max_duration IS NULL
       OR (t.runtime_minutes > 0 AND t.runtime_minutes <= @max_duration))
  AND (@genre_ids = '' OR EXISTS (
    SELECT 1
    FROM title_genres g
    WHERE g.title_id = t.id AND FIND_IN_SET(g.genre_id, @genre_ids) > 0
  ));
```

## Automated verification

Run `mvn clean verify` with Docker for the unit and MySQL integration tests.
