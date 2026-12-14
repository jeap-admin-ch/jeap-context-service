package ch.admin.bit.jeap.context.domain.ingest;

import java.util.List;

/**
 * A structure-aware chunking strategy for some kinds of files: it finds the sections of a file - declarations,
 * headings, keys, blocks - and {@link ChunkingStrategies} turns them into chunks of bounded size.
 * <p>
 * A plugin point, not a port: there are as many as there are strategies, the built-in ones of the domain and those of
 * adapter modules (Tree-sitter). {@link ChunkingStrategies} injects every bean of this type.
 */
public interface ContentChunker {

    /** The id stored with every chunk as its parser strategy, e.g. {@code markdown}, {@code treesitter-java}. */
    String strategy();

    /**
     * The version of the strategy's output. Raise it when the same file would be chunked differently: files of a
     * revision chunked by another version are parsed again instead of being reused.
     */
    int version();

    boolean supports(FileClassifier.FileClass fileClass);

    /**
     * The sections of a file: flat, not overlapping, with 1-based inclusive line ranges. Lines covered by no section
     * are chunked as they are. Returning no section means the file has no structure this strategy recognises; throwing
     * means it could not be parsed - both lead to generic chunking, only the second is counted as a fallback.
     *
     * @param text  the content of the file
     * @param lines its lines, as {@link GenericTextChunker#lines(String)} splits them
     */
    List<Section> sections(String text, List<String> lines);

    /**
     * @param startLine   first line, 1-based
     * @param endLine     last line, inclusive
     * @param headingPath where the section is in the file's structure, outermost first, joined with {@code " > "}
     * @param symbolName  the name of the declaration, heading, key or block
     * @param symbolKind  what kind of thing it is
     */
    record Section(int startLine, int endLine, String headingPath, String symbolName, String symbolKind) {
    }
}
