package ch.admin.bit.jeap.context.domain.port;

import ch.admin.bit.jeap.context.domain.ingest.ContentKind;

import java.util.List;

/**
 * Restrictions of a search, applied identically by every retrieval path.
 *
 * @param repositoryIds the repositories to search; never empty - an unrestricted search names all configured ones
 * @param pathPrefix    only files whose path starts with this
 * @param language      only files of this language
 * @param fileType      only files of this type (extension)
 * @param contentKind   only source, documentation, configuration or test code
 * @param excludeTests  leave out test code ({@link ContentKind#TEST}); the search leaves it out unless it is asked for
 *                      or the query is about testing ({@code HybridSearchService})
 */
public record SearchFilters(List<String> repositoryIds, String pathPrefix, String language, String fileType,
                            String contentKind, boolean excludeTests) {

    /** Filters that leave no content kind out. */
    public SearchFilters(List<String> repositoryIds, String pathPrefix, String language, String fileType,
                         String contentKind) {
        this(repositoryIds, pathPrefix, language, fileType, contentKind, false);
    }

    /** The same filters, leaving out test code. */
    public SearchFilters excludingTests() {
        return new SearchFilters(repositoryIds, pathPrefix, language, fileType, contentKind, true);
    }

    /** The same filters, for test code only. */
    public SearchFilters onlyTests() {
        return new SearchFilters(repositoryIds, pathPrefix, language, fileType, ContentKind.TEST.id(), false);
    }

    /** The same filters, for other repositories. */
    public SearchFilters withRepositories(List<String> repositories) {
        return new SearchFilters(repositories, pathPrefix, language, fileType, contentKind, excludeTests);
    }
}
