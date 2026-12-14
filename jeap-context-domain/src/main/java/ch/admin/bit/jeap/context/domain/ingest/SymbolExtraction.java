package ch.admin.bit.jeap.context.domain.ingest;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Chooses the symbol extractor of a file. A file no extractor supports, or one fails on, has no symbols - it is still
 * indexed and searchable, it is just not navigable.
 * <p>
 * <b>Code navigation covers main code only</b> ({@link #covers}): the symbols and references of test code are neither
 * extracted nor copied from the previous revision. They made up most of the stored references - every test calls the
 * code under test many times - while navigation answers questions about the code itself; test code stays in the
 * search index.
 */
public class SymbolExtraction {

    /**
     * The version of which files have symbols ({@link #covers}). Raise it whenever that changes: it is part of the
     * fingerprint of a run, so every repository is indexed once more, and the files reused from the previous revision
     * are copied with or without their symbols as {@link #covers} now decides - without being embedded again. Unlike
     * {@link #fingerprint()}, it is not part of the reuse fingerprint, which would re-embed every file.
     */
    public static final int SCOPE_VERSION = 1;

    private final List<SymbolExtractor> extractors;

    public SymbolExtraction(List<SymbolExtractor> extractors) {
        this.extractors = List.copyOf(extractors);
    }

    public SymbolExtractor.Extraction extract(FileClassifier.FileClass fileClass, String path, String text) {
        for (SymbolExtractor extractor : extractors) {
            if (extractor.supports(fileClass)) {
                try {
                    return extractor.extract(path, text);
                } catch (RuntimeException | StackOverflowError e) {
                    return SymbolExtractor.Extraction.NONE;
                }
            }
        }
        return SymbolExtractor.Extraction.NONE;
    }

    /** Whether code navigation covers a file: it does not cover test code. */
    public static boolean covers(FileClassifier.FileClass fileClass) {
        return fileClass.contentKind() != ContentKind.TEST;
    }

    /** Every extractor with its version, for the reuse fingerprint. */
    public String fingerprint() {
        return extractors.stream()
                .map(extractor -> "symbols:" + extractor.strategy() + "=" + extractor.version())
                .sorted()
                .collect(Collectors.joining(";"));
    }
}
