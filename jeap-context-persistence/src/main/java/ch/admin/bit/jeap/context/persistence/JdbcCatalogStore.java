package ch.admin.bit.jeap.context.persistence;

import ch.admin.bit.jeap.db.tx.RetryOnDatabaseFailover;
import ch.admin.bit.jeap.context.domain.port.CatalogStore;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.DiscoveredRepository;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.Found;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.Unavailable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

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
    @Transactional
    public Optional<Instant> reconcileSources(Collection<String> configured, Duration grace, boolean discoveryComplete) {
        Object keys = configured.toArray(String[]::new);
        jdbc.update("""
                UPDATE discovery_source SET missing_since = NULL
                WHERE source = ANY (?) AND missing_since IS NOT NULL
                """, keys);
        if (!discoveryComplete) {
            return Optional.empty();
        }
        jdbc.update("""
                UPDATE discovery_source SET missing_since = now()
                WHERE NOT (source = ANY (?)) AND missing_since IS NULL
                """, keys);
        jdbc.update("""
                DELETE FROM discovery_source
                WHERE NOT (source = ANY (?)) AND missing_since <= now() - (? * interval '1 millisecond')
                """, keys, grace.toMillis());
        Timestamp firstMissing = jdbc.queryForObject("""
                SELECT min(missing_since) FROM discovery_source WHERE NOT (source = ANY (?))
                """, Timestamp.class, keys);
        return Optional.ofNullable(firstMissing).map(timestamp -> timestamp.toInstant().plus(grace));
    }

    @Override
    public boolean needsReconciliation(Duration grace, Collection<String> knownRepositoryIds) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM missing_repository WHERE missing_since <= now() - (? * interval '1 millisecond')
                    UNION ALL
                    SELECT 1 FROM discovery_source WHERE missing_since <= now() - (? * interval '1 millisecond')
                    UNION ALL
                    SELECT 1 FROM repository_state s
                    WHERE s.queued_at IS NOT NULL AND NOT (s.repository_id = ANY (?))
                      AND NOT EXISTS (SELECT 1 FROM missing_repository m WHERE m.repository_id = s.repository_id)
                )
                """, Boolean.class, grace.toMillis(), grace.toMillis(), knownRepositoryIds.toArray(String[]::new)));
    }

    @Override
    public void clearMissing(Collection<String> repositoryIds) {
        jdbc.update("DELETE FROM missing_repository WHERE repository_id = ANY (?)",
                (Object) repositoryIds.toArray(String[]::new));
    }

    @RetryOnDatabaseFailover
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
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
            if (ofSource != null) {
                ofSource.add(new DiscoveredRepository(rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getBoolean(5), rs.getBoolean(6)));
            }
        }, keys);
        Map<String, List<Unavailable>> unavailable = new HashMap<>();
        jdbc.query("""
                SELECT u.source, u.name, u.reason FROM unavailable_repository u
                JOIN discovery_source s ON s.source = u.source AND s.listed_at = u.listed_at
                WHERE u.source = ANY (?)
                """, rs -> {
            unavailable.computeIfAbsent(rs.getString(1), key -> new ArrayList<>())
                    .add(new Unavailable(rs.getString(2), rs.getString(3)));
        }, keys);
        Map<String, Listing> listings = new LinkedHashMap<>();
        listedAt.forEach((source, at) -> listings.put(source,
                new Listing(at, repositories.get(source), unavailable.getOrDefault(source, List.of()))));
        return listings;
    }

    @Override
    public Listing saveListing(String source, Found found) {
        // a name listed twice, e.g. on two pages, is stored once; this replica must report what the others read
        var repositories = firstByName(found.repositories(), DiscoveredRepository::name);
        var unavailable = firstByName(found.unavailable(), Unavailable::name);
        // Overlapping pages may show a status change. Keep the entry with usable clone metadata.
        unavailable.keySet().removeAll(repositories.keySet());
        return transaction.execute(status -> {
            Timestamp listedAt = jdbc.queryForObject("""
                    INSERT INTO discovery_source (source, listed_at) VALUES (?, now())
                    ON CONFLICT (source) DO UPDATE SET listed_at = excluded.listed_at, missing_since = NULL
                    RETURNING listed_at
                    """, Timestamp.class, source);
            jdbc.update("DELETE FROM discovered_repository WHERE source = ?", source);
            jdbc.batchUpdate("""
                    INSERT INTO discovered_repository (source, name, clone_uri, default_branch, archived, fork)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT (source, name) DO NOTHING
                    """, repositories.values(), 500, (ps, repository) -> {
                ps.setString(1, source);
                ps.setString(2, repository.name());
                ps.setString(3, repository.cloneUri());
                ps.setString(4, repository.defaultBranch());
                ps.setBoolean(5, repository.archived());
                ps.setBoolean(6, repository.fork());
            });
            jdbc.update("DELETE FROM unavailable_repository WHERE source = ?", source);
            jdbc.batchUpdate("""
                    INSERT INTO unavailable_repository (source, listed_at, name, reason) VALUES (?, ?, ?, ?)
                    ON CONFLICT (source, name) DO NOTHING
                    """, unavailable.values(), 500, (ps, repository) -> {
                ps.setString(1, source);
                ps.setTimestamp(2, listedAt);
                ps.setString(3, repository.name());
                ps.setString(4, repository.reason());
            });
            return new Listing(listedAt.toInstant(), List.copyOf(repositories.values()), List.copyOf(unavailable.values()));
        });
    }

    private static <T> Map<String, T> firstByName(List<T> entries, Function<T, String> name) {
        Map<String, T> byName = new LinkedHashMap<>();
        entries.forEach(entry -> byName.putIfAbsent(name.apply(entry), entry));
        return byName;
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
