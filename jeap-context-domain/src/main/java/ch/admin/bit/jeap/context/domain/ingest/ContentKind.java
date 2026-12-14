package ch.admin.bit.jeap.context.domain.ingest;

import java.util.Locale;

/**
 * What a file is to a reader: code, documentation, configuration or test code. Derived from its path, it lets a search
 * be restricted to documentation, keeps test code out of a search unless it is asked for, and it is the dimension along
 * which source and documentation can later be authorized separately.
 */
public enum ContentKind {
    SOURCE, DOCUMENTATION, CONFIG,
    /** Everything below a test directory and test files by name, whatever their language (see {@link FileClassifier}). */
    TEST;

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static ContentKind fromId(String id) {
        return valueOf(id.toUpperCase(Locale.ROOT));
    }
}
