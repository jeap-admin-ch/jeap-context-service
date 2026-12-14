package ch.admin.bit.jeap.context.domain.port;

import ch.admin.bit.jeap.context.domain.IndexingProperties;

/**
 * The files of the head commit of a repository's configured branch.
 */
public interface RepositorySnapshots {

    /**
     * Fetches the head commit of the repository's configured branch. Close the snapshot to release what it holds.
     *
     * @throws EmptyRepositoryException if the repository has no commit at all - nothing to index, not a failure
     */
    Snapshot open(IndexingProperties.Repository repository);

    /** The repository exists but holds no commit: it was created and nothing was pushed yet. */
    class EmptyRepositoryException extends RuntimeException {

        public EmptyRepositoryException(String message) {
            super(message);
        }
    }

    /**
     * The files of one commit.
     */
    interface Snapshot extends AutoCloseable {

        String commitSha();

        /** The branch the commit is the head of, if known. */
        String branch();

        /** Bytes the snapshot occupies on the local disk, to enforce the repository size limit. */
        long sizeOnDisk();

        /** Visits every entry of the commit's tree, in path order. */
        void forEachEntry(EntryVisitor visitor);

        @Override
        void close();
    }

    /**
     * @param path        path relative to the repository root, with {@code /}
     * @param blobId      the Git object id of the content
     * @param regularFile false for symbolic links and submodules, which have no content of this repository
     * @param size        size of the content in bytes, known without loading it
     * @param content     loads the content
     */
    record Entry(String path, String blobId, boolean regularFile, long size, ContentLoader content) {
    }

    @FunctionalInterface
    interface ContentLoader {
        byte[] load();
    }

    @FunctionalInterface
    interface EntryVisitor {
        void visit(Entry entry);
    }
}
