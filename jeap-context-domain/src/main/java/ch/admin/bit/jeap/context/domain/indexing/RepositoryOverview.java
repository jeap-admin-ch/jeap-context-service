package ch.admin.bit.jeap.context.domain.indexing;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.catalog.KnownRepository;
import ch.admin.bit.jeap.context.domain.catalog.RepositoryCatalog;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.RepositoryStatus;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The known repositories together with their indexing status - what the admin API and the statistics tool show.
 * Only repositories the catalog knows appear: a repository removed from the configuration or no longer discovered is
 * no longer shown or searched, even while its index is still in the database.
 */
public class RepositoryOverview {

    /**
     * @param repository how the repository is indexed
     * @param source     {@value RepositoryCatalog#CONFIGURED}, or the source it was discovered from
     * @param status     its indexing status, absent if it was never indexed
     * @param languages  files per language of the active revision, if asked for
     */
    public record Entry(IndexingProperties.Repository repository, String source, RepositoryStatus status,
                        Map<String, Integer> languages) {
    }

    private final RepositoryCatalog catalog;
    private final IndexRepository store;

    public RepositoryOverview(RepositoryCatalog catalog, IndexRepository store) {
        this.catalog = catalog;
        this.store = store;
    }

    public List<Entry> all(boolean withLanguages) {
        return all(withLanguages, null);
    }

    public List<Entry> all(boolean withLanguages, String corpus) {
        List<KnownRepository> repositories = catalog.repositories().stream()
                .filter(entry -> corpus == null || entry.repository().corpus().equals(corpus))
                .toList();
        Map<String, RepositoryStatus> status = store.status(repositories.stream().map(KnownRepository::id).toList());
        return repositories.stream()
                .map(repository -> entry(repository, status.get(repository.id()), withLanguages))
                .toList();
    }

    public Optional<Entry> one(String repositoryId, boolean withLanguages) {
        return catalog.repository(repositoryId).map(repository -> entry(repository,
                store.status(List.of(repositoryId)).get(repositoryId), withLanguages));
    }

    private Entry entry(KnownRepository repository, RepositoryStatus status, boolean withLanguages) {
        Map<String, Integer> languages = withLanguages && status != null && status.activeRevision() != null
                ? store.languages(status.activeRevision().id())
                : Map.of();
        return new Entry(repository.repository(), repository.source(), status, languages);
    }
}
