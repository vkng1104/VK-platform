package com.vkplatform.iam.verification.infrastructure.persistence;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs the migration on data from before it, in a database of its own. */
@SpringBootTest(properties = "iam.email.cleanup-enabled=false")
class OneActiveChallengeMigrationIntegrationTest {
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DataSourceProperties database;

    @Test
    void keepsOnlyTheNewestOfDuplicateActiveChallenges() {
        String name = "migration_" + UUID.randomUUID().toString().replace("-", "");
        jdbcTemplate.execute("CREATE DATABASE " + name);
        try {
            DriverManagerDataSource dataSource = new DriverManagerDataSource(
                    database.determineUrl().replaceFirst("/[^/?]+($|\\?)", "/" + name + "$1"),
                    database.determineUsername(),
                    database.determinePassword()
            );
            JdbcTemplate old = new JdbcTemplate(dataSource);
            Flyway.configure().dataSource(dataSource).target("12").load().migrate();
            insert(old, 1, "sign_in", 1);
            insert(old, 2, "sign_in", 2);
            insert(old, 3, "sign_in", 2);
            insert(old, 4, "restricted_resource_access", 1);

            Flyway.configure().dataSource(dataSource).target("13").load().migrate();

            assertThat(old.queryForList("""
                    SELECT id::text FROM iam_identity.email_verification_challenges
                    WHERE invalidated_at IS NULL ORDER BY id
                    """, String.class)).containsExactly(id(3), id(4));
        } finally {
            jdbcTemplate.execute("DROP DATABASE " + name + " WITH (FORCE)");
        }
    }

    private static void insert(JdbcTemplate jdbc, int number, String purpose, int minute) {
        jdbc.update("""
                INSERT INTO iam_identity.email_verification_challenges (
                    id, purpose, email_fingerprint, otp_digest, max_attempts,
                    expires_at, resend_not_before, delivery_status, created_at
                )
                SELECT ?::uuid, ?, sha256('email'), sha256('code'), 5,
                       t + interval '5 minutes', t + interval '1 minute', 'pending', t
                FROM (SELECT timestamptz '2027-01-01 00:00Z' + ? * interval '1 minute' AS t) AS created
                """, id(number), purpose, minute);
    }

    private static String id(int number) {
        return "00000000-0000-4000-8000-00000000000" + number;
    }
}
