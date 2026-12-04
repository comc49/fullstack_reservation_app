package com.koobrian.reservations.auth;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class RefreshTokenRepository {

    private final JdbcClient jdbcClient;

    public RefreshTokenRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    // Saves a new refresh token (its hash, never the token itself).
    public void insert(long personId, String tokenHash, UUID familyId, Instant expiresAt) {
        jdbcClient
            .sql("""
                INSERT INTO refresh_tokens (person_id, family_id, token_hash, expires_at)
                VALUES (:personId, :familyId, :tokenHash, :expiresAt)
                """)
            .param("personId", personId)
            .param("tokenHash", tokenHash)
            .param("familyId", familyId)
            .param("expiresAt", expiresAt.atOffset(ZoneOffset.UTC))       // see the note about Instant
            .update();                           // INSERT returns no rows, so update() instead of query()
    }

    // ClaimedToken.java: what the winning UPDATE returns
    public record ClaimedToken(long id, long personId, UUID familyId) {
    }

    // RefreshTokenRow.java: a row looked up after a failed claim
    public record RefreshTokenRow(long id, UUID familyId, OffsetDateTime usedAt, OffsetDateTime revokedAt) {
    }

    // Marks the token used, only if it is still usable. Empty means it was not.
    public Optional<ClaimedToken> claim(String tokenHash) {
        return jdbcClient
            .sql("""
                UPDATE refresh_tokens
                SET used_at = now()
                WHERE token_hash = :tokenHash
                AND used_at IS NULL
                AND revoked_at IS NULL                   -- blank 1
                AND expires_at >  now()                     -- blank 2
                RETURNING id, person_id, family_id
                """)
            .param("tokenHash", tokenHash)
            .query((resultSet, rowNumber) -> new ClaimedToken(
                resultSet.getLong("id"),
                resultSet.getLong("person_id"),
                resultSet.getObject("family_id", UUID.class)
            ))
            .optional();                          // 0 rows → Optional.empty(), 1 row → the value
    }

    // Looks a token up after a failed claim, to find out why it failed.
    public Optional<RefreshTokenRow> findByHash(String tokenHash) {
        return jdbcClient
            .sql("""
                SELECT id, family_id, used_at, revoked_at
                FROM refresh_tokens
                WHERE token_hash = :tokenHash
                """)
            .param("tokenHash", tokenHash)
            .query((resultSet, rowNumber) -> new RefreshTokenRow(
                resultSet.getLong("id"),
                resultSet.getObject("family_id", UUID.class),
                resultSet.getObject("used_at", OffsetDateTime.class),
                resultSet.getObject("revoked_at", OffsetDateTime.class)
            ))
            .optional();
    }

    // Theft detected: shut down every token in this sign-in's chain.
    public void revokeFamily(UUID familyId) {
        jdbcClient
            .sql("""
                UPDATE refresh_tokens                          -- blank 3
                set revoked_at = now()
                WHERE family_id = :familyId
                    AND revoked_at IS NULL
                """)
            .param("familyId", familyId)
            .update();
    }
}
