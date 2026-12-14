package ch.admin.bit.jeap.context.persistence;

import ch.admin.bit.jeap.db.tx.RetryOnDatabaseFailover;
import ch.admin.bit.jeap.context.domain.port.CatalogStore;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.DiscoveredRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The listings of the sources and the missing repositories, in the tables {@code discovery_source},
 * {@code discovered_repository} and {@code missing_repository}.
 */
public class JdbcCatalogStore implements CatalogStore {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public JdbcCatalogStore(JdbcTemplate jdbc, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    @Override
    public void removeUnconfiguredSources(Collection<String> configured) {
        jdbc.update("DELETE FROM discovery_source WHERE NOT (source = ANY (?))", (Object) configured.toArray(String[]::new));
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true)
    @Override
    public Map<String, Listing> listings(Collection<String> sources) {
        Map<String, Instant> listedAt = new LinkedHashMap<>();
        Map<String, List<DiscoveredRepository>> repositories = new HashMap<>();
        if (sources.isEmpty()) {
            return Map.of();
        }
        Object keys = sources.toArray(String[]::new);
        jdbc.query("SELECT source, listed_at FROM discovery_source WHERE source = ANY (?)", rs -> {
            listedAt.put(rs.getString(1), rs.getTimestamp(2).toInstant());
            repositories.put(rs.getString(1), new ArrayList<>());
        }, keys);
        jdbc.query("""
                SELECT source, name, clone_uri, default_branch, archived, fork FROM discovered_repository
                WHERE source = ANY (?) ORDER BY source, name
                """, rs -> {
            List<DiscoveredRepository> ofSource = repositories.get(rs.getString(1));
            // a listing replaced between the two reads: its rows belong to the next read
            if (ofSource != null) {
                ofSource.add(new DiscoveredRepository(rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getBoolean(5), rs.getBoolean(6)));
            }
        }, keys);
        Map<String, Listing> listings = new LinkedHashMap<>();
        listedAt.forEach((source, at) -> listings.put(source, new Listing(at, repositories.get(source))));
        return listings;
    }

    @Override
    public Instant saveListing(String source, List<DiscoveredRepository> repositories) {
        return transaction.execute(status -> {
            Timestamp listedAt = jdbc.queryForObject("""
                    INSERT INTO discovery_source (source, listed_at) VALUES (?, now())
                    ON CONFLICT (source) DO UPDATE SET listed_at = excluded.listed_at
                    RETURNING listed_at
                    """, Timestamp.class, source);
            jdbc.update("DELETE FROM discovered_repository WHERE source = ?", source);
            jdbc.batchUpdate("""
                    INSERT INTO discovered_repository (source, name, clone_uri, default_branch, archived, fork)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT (source, name) DO NOTHING
                    """, repositories, 500, (ps, repository) -> {
                ps.setString(1, source);
                ps.setString(2, repository.name());
                ps.setString(3, repository.cloneUri());
                ps.setString(4, repository.defaultBranch());
                ps.setBoolean(5, repository.archived());
                ps.setBoolean(6, repository.fork());
            });
            return listedAt.toInstant();
        });
    }

    @Override
    public Missing markMissing(Collection<String> repositoryIds) {
        Object ids = repositoryIds.toArray(String[]::new);
        return transaction.execute(status -> {
            jdbc.update("DELETE FROM missing_repository WHERE NOT (repository_id = ANY (?))", ids);
            jdbc.update("""
                    INSERT INTO missing_repository (repository_id, missing_since)
                    SELECT unnest(?::text[]), now()
                    ON CONFLICT (repository_id) DO NOTHING
                    """, ids);
            Map<String, Instant> since = new HashMap<>();
            jdbc.query("SELECT repository_id, missing_since FROM missing_repository", rs -> {
                since.put(rs.getString(1), rs.getTimestamp(2).toInstant());
            });
            Timestamp now = jdbc.queryForObject("SELECT now()", Timestamp.class);
            return new Missing(now.toInstant(), since);
        });
    }
}
