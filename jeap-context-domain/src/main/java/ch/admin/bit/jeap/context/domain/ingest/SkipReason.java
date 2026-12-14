package ch.admin.bit.jeap.context.domain.ingest;

import java.util.Locale;

/**
 * Why a file of a repository was not indexed. Every skipped file is counted under exactly one reason, so that nothing
 * disappears silently.
 */
public enum SkipReason {
    /** Matches an exclude pattern (vendor and build directories, lock files, boilerplate, ...), or below {@code .git}. */
    EXCLUDED,
    /** Matches no include pattern: not a kind of file this instance indexes. */
    NOT_INCLUDED,
    /** A symbolic link or a submodule: not content of this repository. */
    NOT_A_FILE,
    /** Known binary extension, or NUL bytes in the content. */
    BINARY,
    /** Larger than the configured maximum; not read at all. */
    OVERSIZE,
    /** Not decodable as UTF-8. */
    NOT_UTF8;

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }
}
