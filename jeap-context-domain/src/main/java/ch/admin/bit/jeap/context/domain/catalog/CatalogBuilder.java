package ch.admin.bit.jeap.context.domain.catalog;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.port.CatalogStore;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.DiscoveredRepository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Merges the configured repositories and the listings of the sources into one list of known repositories.
 * <p>
 * Configured repositories come first and keep their ids. The repositories of a source follow in the order of the
 * sources in the configuration, each source's by name. A listed repository is left out if it is archived or a fork
 * (unless the source includes them), if its name matches no {@code include-repositories} pattern (when there are any)
 * or an {@code exclude-repositories} pattern, and if its id is already taken - by a configured repository, by an
 * earlier source, or by a repository of the same source whose name gives the same id. The ids of a source's
 * repositories therefore do not depend on the order in which the source lists them.
 */
final class CatalogBuilder {

    private CatalogBuilder() {
    }

    /**
     * @param repositories the known repositories, configured ones first
     * @param counts       what became of the listing of each source that has one, by source
     */
    record Built(List<KnownRepository> repositories, Map<String, Counts> counts) {
    }

    record Counts(int found, int included, int excludedByPattern, int archived, int forks,
                  List<SourceReport.Skipped> skipped) {
    }

    static Built build(List<IndexingProperties.Repository> configured, List<IndexingProperties.Source> sources,
                       Map<String, CatalogStore.Listing> listings) {
        Map<String, KnownRepository> byId = new LinkedHashMap<>();
        for (IndexingProperties.Repository repository : configured) {
            byId.put(repository.id(), new KnownRepository(repository, RepositoryCatalog.CONFIGURED));
        }
        Map<String, Counts> counts = new LinkedHashMap<>();
        for (IndexingProperties.Source source : sources) {
            CatalogStore.Listing listing = listings.get(source.key());
            if (listing != null) {
                counts.put(source.key(), add(source, listing, byId));
            }
        }
        return new Built(List.copyOf(byId.values()), counts);
    }

    private static Counts add(IndexingProperties.Source source, CatalogStore.Listing listing,
                              Map<String, KnownRepository> byId) {
        List<Pattern> includes = source.includeRepositories().stream().map(RepositoryIds::namePattern).toList();
        List<Pattern> excludes = source.excludeRepositories().stream().map(RepositoryIds::namePattern).toList();
        int included = 0;
        int excludedByPattern = 0;
        int archived = 0;
        int forks = 0;
        List<SourceReport.Skipped> skipped = new ArrayList<>();
        List<DiscoveredRepository> byName = listing.repositories().stream()
                .sorted(Comparator.comparing(DiscoveredRepository::name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(DiscoveredRepository::name))
                .toList();
        for (DiscoveredRepository found : byName) {
            if (found.archived() && !source.includeArchived()) {
                archived++;
                continue;
            }
            if (found.fork() && !source.includeForks()) {
                forks++;
                continue;
            }
            if (!includes.isEmpty() && !matchesAny(includes, found.name()) || matchesAny(excludes, found.name())) {
                excludedByPattern++;
                continue;
            }
            Optional<String> id = RepositoryIds.of(source.idPrefix(), found.name());
            if (id.isEmpty()) {
                skipped.add(new SourceReport.Skipped(found.name(), null, "its name gives no id"));
                continue;
            }
            KnownRepository taken = byId.get(id.get());
            if (taken != null) {
                skipped.add(new SourceReport.Skipped(found.name(), id.get(), RepositoryCatalog.CONFIGURED.equals(
                        taken.source()) ? "the id is taken by a configured repository"
                        : "the id is taken by a repository of " + taken.source()));
                continue;
            }
            IndexingProperties.Repository repository;
            try {
                repository = new IndexingProperties.Repository(id.get(), found.cloneUri(),
                        blankToNull(found.defaultBranch()), source.excludePatterns(), source.credentials(),
                        source.includePatterns(), source.corpus());
            } catch (IllegalArgumentException e) {
                skipped.add(new SourceReport.Skipped(found.name(), id.get(), e.getMessage()));
                continue;
            }
            byId.put(id.get(), new KnownRepository(repository, source.key()));
            included++;
        }
        return new Counts(listing.repositories().size(), included, excludedByPattern, archived, forks, skipped);
    }

    private static boolean matchesAny(List<Pattern> patterns, String name) {
        return patterns.stream().anyMatch(pattern -> pattern.matcher(name).matches());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
