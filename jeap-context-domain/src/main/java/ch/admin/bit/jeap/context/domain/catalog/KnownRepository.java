package ch.admin.bit.jeap.context.domain.catalog;

import ch.admin.bit.jeap.context.domain.IndexingProperties;

/**
 * A repository the service knows: configured one by one, or discovered from a source.
 *
 * @param repository how it is indexed, as if it were configured - with the id, clone URI, branch, credentials and
 *                   patterns of a discovered repository derived from its source
 * @param source     {@value RepositoryCatalog#CONFIGURED} for a repository of {@code jeap.context.repositories}, the
 *                   key of its source otherwise ({@code github:<organisation>},
 *                   {@code bitbucket:<project key>})
 */
public record KnownRepository(IndexingProperties.Repository repository, String source) {

    public String id() {
        return repository.id();
    }
}
