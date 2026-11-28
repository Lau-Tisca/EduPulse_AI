package com.edupulse.ingeststatic.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcVectorStoreChecksumRepository implements VectorStoreChecksumRepository {

    private static final String EXISTS_SQL = """
            SELECT COUNT(*)
            FROM vector_store
            WHERE metadata->>'doc_id' = ?
              AND metadata->>'checksum' = ?
            """;

    private final JdbcTemplate jdbcTemplate;

    public JdbcVectorStoreChecksumRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public boolean hasActiveIndexedVersion(String docId) {
        ensureStateTable();
        if (hasActiveDynamicClaim(docId)) {
            return true;
        }
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM vector_store v
                WHERE v.metadata->>'doc_id' = ?
                  AND (
                        (v.metadata->>'version' IS NOT NULL AND v.metadata->>'version' <> '1')
                        OR v.metadata->>'is_latest' = 'false'
                        OR (
                             v.metadata->>'is_latest' = 'true'
                             AND NOT EXISTS (
                                 SELECT 1 FROM static_ingest_state s
                                 WHERE s.doc_id = v.metadata->>'doc_id'
                                   AND s.status = 'FAILED'
                             )
                        )
                  )
                """, Integer.class, docId);
        return count != null && count > 0;
    }

    private boolean hasActiveDynamicClaim(String docId) {
        Boolean dynamicTableExists = jdbcTemplate.queryForObject("""
                SELECT to_regclass('dynamic_ingest_state') IS NOT NULL
                """, Boolean.class);
        if (!Boolean.TRUE.equals(dynamicTableExists)) {
            return false;
        }
        Integer activeClaims = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM dynamic_ingest_state
                WHERE doc_id = ?
                  AND status = 'CLAIMED'
                  AND updated_at >= CURRENT_TIMESTAMP - INTERVAL '15 minutes'
                """, Integer.class, docId);
        return activeClaims != null && activeClaims > 0;
    }

    @Override
    public boolean tryClaim(String docId, String checksum) {
        ensureStateTable();
        if (hasActiveIndexedVersion(docId)) {
            return false;
        }

        Boolean claimed;
        try {
            claimed = jdbcTemplate.queryForObject("""
                    INSERT INTO static_ingest_state (doc_id, checksum, status)
                    VALUES (?, ?, 'CLAIMED')
                    ON CONFLICT (doc_id) DO UPDATE
                        SET checksum = EXCLUDED.checksum,
                            status = 'CLAIMED',
                            updated_at = CURRENT_TIMESTAMP
                    WHERE static_ingest_state.status = 'FAILED'
                    RETURNING TRUE
                    """, Boolean.class, docId, checksum);
        } catch (EmptyResultDataAccessException ex) {
            return false;
        }
        if (!Boolean.TRUE.equals(claimed)) {
            return false;
        }
        // Only remove rows written by ingest-static (version=1, is_latest=true); never touch
        // dynamic in-flight (is_latest=false) or versioned chunks.
        jdbcTemplate.update("""
                DELETE FROM vector_store
                WHERE metadata->>'doc_id' = ?
                  AND metadata->>'version' = '1'
                  AND metadata->>'is_latest' = 'true'
                """, docId);
        return true;
    }

    @Override
    public int resetInterruptedClaims() {
        ensureStateTable();
        return jdbcTemplate.update("""
                UPDATE static_ingest_state
                SET status = 'FAILED', updated_at = CURRENT_TIMESTAMP
                WHERE status = 'CLAIMED'
                """);
    }

    @Override
    public void markCompleted(String docId, String checksum) {
        jdbcTemplate.update("""
                UPDATE static_ingest_state
                SET status = 'COMPLETED', updated_at = CURRENT_TIMESTAMP
                WHERE doc_id = ? AND checksum = ?
                """, docId, checksum);
    }

    @Override
    public void markFailed(String docId, String checksum) {
        jdbcTemplate.update("""
                UPDATE static_ingest_state
                SET status = 'FAILED', updated_at = CURRENT_TIMESTAMP
                WHERE doc_id = ? AND checksum = ?
                """, docId, checksum);
    }

    @Override
    public void deleteByDocIdAndChecksum(String docId, String checksum) {
        jdbcTemplate.update("""
                DELETE FROM vector_store
                WHERE metadata->>'doc_id' = ?
                  AND metadata->>'version' = '1'
                  AND metadata->>'is_latest' = 'true'
                  AND metadata->>'checksum' = ?
                """, docId, checksum);
    }

    @Override
    public boolean existsByDocIdAndChecksum(String docId, String checksum) {
        Integer count = jdbcTemplate.queryForObject(EXISTS_SQL, Integer.class, docId, checksum);
        return count != null && count > 0;
    }

    private void ensureStateTable() {
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS static_ingest_state (
                    doc_id VARCHAR(255) PRIMARY KEY,
                    checksum VARCHAR(64) NOT NULL,
                    status VARCHAR(16) NOT NULL,
                    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
                )
                """);
    }
}
