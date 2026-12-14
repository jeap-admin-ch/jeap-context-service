package ch.admin.bit.jeap.context.domain.port;

import ch.admin.bit.jeap.context.domain.IndexingProperties;

import java.util.List;

/**
 * Lists the repositories of a source - all of them, or none: a listing that could not be completed (an HTTP error, a
 * page that failed, a timeout) fails as a whole, so that a repository is never taken for gone because a page of the
 * listing was missing. Filtering (patterns, archived repositories, forks) and ids are the domain's business; the
 * adapter reports what the source holds, and which of its repositories cannot be cloned at all.
 */
public interface RepositoryDiscovery {

    /**
     * @throws DiscoveryException if the source could not be listed completely
     */
    Found list(IndexingProperties.Source source);

    /**
     * What a listing found.
     *
     * @param repositories the repositories that can be cloned
     * @param unavailable  the repositories the source lists but that cannot be cloned - not Git, not ready, without a
     *                     clone link over HTTP
     */
    record Found(List<DiscoveredRepository> repositories, List<Unavailable> unavailable) {

        public Found {
            repositories = List.copyOf(repositories);
            unavailable = List.copyOf(unavailable);
        }

        public static Found of(List<DiscoveredRepository> repositories) {
            return new Found(repositories, List.of());
        }
    }

    /**
     * A repository of a source.
     *
     * @param name          its name within the source, as the source spells it
     * @param cloneUri      where it is cloned from, without credentials
     * @param defaultBranch its default branch, if the source says
     * @param archived      whether it is archived (read-only)
     * @param fork          whether it is a fork of another repository
     */
    record DiscoveredRepository(String name, String cloneUri, String defaultBranch, boolean archived, boolean fork) {
    }

    /**
     * A repository of a source that cannot be cloned.
     *
     * @param name   its name within the source
     * @param reason why it cannot be cloned
     */
    record Unavailable(String name, String reason) {
    }

    /** A source could not be listed completely. The message says why, and never contains credentials. */
    class DiscoveryException extends RuntimeException {

        public DiscoveryException(String message) {
            super(message);
        }

        public DiscoveryException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
