package com.team262.moviematch.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.team262.moviematch.exception.ErrorCode;
import com.team262.moviematch.exception.ex.UnauthorizedException;
import com.team262.moviematch.model.Participant;
import com.team262.moviematch.model.User;
import com.team262.moviematch.service.ParticipantTokenService;
import com.team262.moviematch.service.account.ParticipantLinkService;
import com.team262.moviematch.service.impl.ParticipantAccessServiceImpl;
import com.team262.moviematch.service.impl.ParticipantTokenServiceImpl;
import jakarta.persistence.EntityManager;
import java.sql.DriverManager;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.containers.MySQLContainer;

@DataJpaTest(showSql = false, properties = "spring.jpa.hibernate.ddl-auto=validate")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({ParticipantTokenMigrationTest.LegacyDatabase.class, ParticipantTokenServiceImpl.class,
        ParticipantLinkService.class, ParticipantAccessServiceImpl.class})
class ParticipantTokenMigrationTest {
    private static final long PARTICIPANT_ID = 42;
    private static final String TOKEN = "5a5e13b3-0ab7-49e1-b8a4-b7e7a95a5d3c";
    private static final String LEGACY_ALIAS = TOKEN.toUpperCase(Locale.ROOT) + " ";
    private static final LocalDateTime ISSUED_AT =
            LocalDateTime.now().minusHours(23).truncatedTo(ChronoUnit.MICROS);

    @Autowired ParticipantTokenService tokens;
    @Autowired ParticipantLinkService linking;
    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entities;

    @Test
    void migratedTokenStillAuthenticatesAndCanLinkFinishedGameUntilItsOriginalExpiry() {
        Participant participant = tokens.requireParticipant(TOKEN);
        assertThat(participant.getId()).isEqualTo(PARTICIPANT_ID);
        assertThat(participant.getTokenCreatedAt()).isEqualTo(ISSUED_AT);
        assertThat(tokens.requireParticipant(LEGACY_ALIAS).getId()).isEqualTo(PARTICIPANT_ID);
        assertThat(jdbc.queryForList("SHOW COLUMNS FROM participants LIKE 'token'")).isEmpty();

        User user = users.save(new User("migration@example.com", "password-hash", "Guest Account"));
        linking.link(user, LEGACY_ALIAS);
        entities.flush();
        assertThat(jdbc.queryForObject("SELECT user_id FROM participants WHERE id = ?", Long.class,
                PARTICIPANT_ID)).isEqualTo(user.getId());
        assertThat(jdbc.queryForObject(
                "SELECT user_id FROM archived_participants WHERE source_participant_id = ?", Long.class,
                PARTICIPANT_ID)).isEqualTo(user.getId());

        jdbc.update("UPDATE participants SET token_created_at = ? WHERE id = ?",
                ISSUED_AT.minusHours(2), PARTICIPANT_ID);
        entities.clear();
        assertThatThrownBy(() -> tokens.requireParticipant(TOKEN))
                .isInstanceOfSatisfying(UnauthorizedException.class,
                        error -> assertThat(error.getCode()).isEqualTo(ErrorCode.INVALID_TOKEN))
                .hasMessage("Participant token has expired");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class LegacyDatabase {
        @Bean
        @ServiceConnection
        MySQLContainer<?> mysqlWithLegacyParticipant() throws Exception {
            MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0.44")
                    .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_unicode_ci");
            mysql.start();
            try (var connection = DriverManager.getConnection(mysql.getJdbcUrl(),
                    mysql.getUsername(), mysql.getPassword());
                    var resources = new ClassLoaderResourceAccessor();
                    var liquibase = new Liquibase("db/changelog/db.changelog-master.yaml", resources,
                            DatabaseFactory.getInstance().findCorrectDatabaseImplementation(
                                    new JdbcConnection(connection)))) {
                var contexts = new Contexts();
                var labels = new LabelExpression();
                int legacyChanges = Math.toIntExact(liquibase.listUnrunChangeSets(contexts, labels).stream()
                        .takeWhile(change -> !change.getId().equals("018-add-participant-token-hash"))
                        .count());
                liquibase.update(legacyChanges, contexts, labels);

                var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
                jdbc.update("INSERT INTO rooms (id, code, status) VALUES (1, 'ABC234', 'FINISHED')");
                jdbc.update("""
                        INSERT INTO participants (id, room_id, name, token, token_created_at)
                        VALUES (?, 1, 'Guest', ?, ?)
                        """, PARTICIPANT_ID, TOKEN.toUpperCase(Locale.ROOT), ISSUED_AT);
                jdbc.update("""
                        INSERT INTO game_session_archives
                            (id, source_room_id, room_code, content_type, finished_at, participant_count)
                        VALUES (1, 1, 'ABC234', 'MOVIES', NOW(6), 1)
                        """);
                jdbc.update("""
                        INSERT INTO archived_participants
                            (session_id, source_participant_id, display_name, was_host)
                        VALUES (1, ?, 'Guest', FALSE)
                        """, PARTICIPANT_ID);
                assertThat(jdbc.queryForObject("SELECT id FROM participants WHERE token = ?", Long.class,
                        TOKEN + " ")).isEqualTo(PARTICIPANT_ID);
                connection.commit();
            } catch (Exception | AssertionError failure) {
                mysql.stop();
                throw failure;
            }
            return mysql;
        }
    }
}
