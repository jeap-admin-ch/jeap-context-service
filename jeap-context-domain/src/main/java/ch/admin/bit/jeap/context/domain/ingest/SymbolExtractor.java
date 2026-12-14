package ch.admin.bit.jeap.context.domain.ingest;

import ch.admin.bit.jeap.context.domain.port.StoredReference;
import ch.admin.bit.jeap.context.domain.port.StoredSymbol;

import java.util.List;

/**
 * Finds the definitions and references of a source file - what code navigation answers from. A plugin point like
 * {@link ContentChunker}: one per language family, collected by {@link SymbolExtraction}.
 */
public interface SymbolExtractor {

    String strategy();

    /** Raise it when the same file would yield other symbols: files extracted by another version are not reused. */
    int version();

    boolean supports(FileClassifier.FileClass fileClass);

    /** @throws RuntimeException if the file cannot be parsed - it then has no symbols */
    Extraction extract(String path, String text);

    record Extraction(List<StoredSymbol> symbols, List<StoredReference> references) {

        public static final Extraction NONE = new Extraction(List.of(), List.of());
    }
}
