package com.wjl.rag.repo;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** kb_meta 的极简键值存取，目前只用来记向量指纹。 */
@Repository
public class MetaRepository {

    private final JdbcTemplate jdbc;

    public MetaRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<String> get(String key) {
        List<String> rows = jdbc.queryForList(
                "SELECT value FROM kb_meta WHERE key = ?", String.class, key);
        return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.get(0));
    }

    public void put(String key, String value) {
        jdbc.update("""
                INSERT INTO kb_meta (key, value, updated_at) VALUES (?, ?, now())
                ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()
                """, key, value);
    }

    public void clear(String key) {
        jdbc.update("DELETE FROM kb_meta WHERE key = ?", key);
    }
}
