package ch.admin.bit.jeap.context.domain.ingest;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Chooses the chunking strategy of a file and applies it, falling back to generic chunking whenever a strategy
 * cannot parse the file - a file is never dropped because its parser failed.
 * <p>
 * The sections a strategy finds become chunks here: adjacent small sections are merged up to the chunk size under
 * their common heading path (a class's getters, a block of short configuration keys), a larger section is split at
 * line boundaries and every part keeps the section's heading path, and lines between sections (imports, preambles)
 * are units of their own. So every line of a file is in a chunk, whatever the strategy.
 */
public class ChunkingStrategies {

    /**
     * @param strategy the strategy whose chunks these are ({@code generic} when none applied or one failed)
     * @param fallback whether a structure-aware strategy failed on the file
     * @param chunks   the chunks, covering every line
     */
    public record ChunkedFile(String strategy, boolean fallback, List<GenericTextChunker.TextChunk> chunks) {
    }

    private static final int GENERIC_VERSION = 1;

    private final List<ContentChunker> chunkers;
    private final GenericTextChunker generic;
    private final int targetChars;

    public ChunkingStrategies(List<ContentChunker> chunkers, int targetChars) {
        this.chunkers = List.copyOf(chunkers);
        this.generic = new GenericTextChunker(targetChars);
        this.targetChars = targetChars;
    }

    public ChunkedFile chunk(FileClassifier.FileClass fileClass, String text) {
        for (ContentChunker chunker : chunkers) {
            if (!chunker.supports(fileClass)) {
                continue;
            }
            try {
                List<String> lines = GenericTextChunker.lines(text);
                List<ContentChunker.Section> sections = chunker.sections(text, lines);
                if (sections.isEmpty()) {
                    break;
                }
                return new ChunkedFile(chunker.strategy(), false, toChunks(lines, sections));
            } catch (RuntimeException | StackOverflowError e) {
                return new ChunkedFile(GenericTextChunker.STRATEGY, true, generic.chunk(text));
            }
        }
        return new ChunkedFile(GenericTextChunker.STRATEGY, false, generic.chunk(text));
    }

    /**
     * What decides how files are chunked: the chunk size and every strategy with its version. Files of a revision
     * chunked under another fingerprint are not reused.
     */
    public String fingerprint() {
        return "size=" + targetChars + ";generic=" + GENERIC_VERSION + ";" + chunkers.stream()
                .map(chunker -> chunker.strategy() + "=" + chunker.version())
                .sorted()
                .collect(Collectors.joining(";"));
    }

    List<GenericTextChunker.TextChunk> toChunks(List<String> lines, List<ContentChunker.Section> sections) {
        List<ContentChunker.Section> ordered = sections.stream()
                .filter(section -> section.startLine() >= 1 && section.endLine() >= section.startLine())
                .sorted(Comparator.comparingInt(ContentChunker.Section::startLine))
                .toList();
        // the units of the file in order: the sections, and the lines between them
        List<ContentChunker.Section> units = new ArrayList<>();
        int next = 1;
        for (ContentChunker.Section section : ordered) {
            int start = Math.max(section.startLine(), next);
            int end = Math.min(section.endLine(), lines.size());
            if (start > end) {
                continue;
            }
            if (start > next) {
                units.add(new ContentChunker.Section(next, start - 1, null, null, null));
            }
            units.add(new ContentChunker.Section(start, end, section.headingPath(), section.symbolName(),
                    section.symbolKind()));
            next = end + 1;
        }
        if (next <= lines.size()) {
            units.add(new ContentChunker.Section(next, lines.size(), null, null, null));
        }
        List<GenericTextChunker.TextChunk> chunks = new ArrayList<>();
        ContentChunker.Section group = null;
        for (ContentChunker.Section unit : units) {
            if (group != null && size(lines, group.startLine(), unit.endLine()) <= targetChars) {
                group = merge(group, unit);
            } else {
                if (group != null) {
                    add(chunks, lines, group.startLine(), group.endLine(), group);
                }
                group = unit;
            }
        }
        if (group != null) {
            add(chunks, lines, group.startLine(), group.endLine(), group);
        }
        return chunks;
    }

    private static int size(List<String> lines, int start, int end) {
        int size = 0;
        for (int line = start; line <= end; line++) {
            size += lines.get(line - 1).length() + 1;
        }
        return size - 1;
    }

    /** Two adjacent units as one: their common heading path; a symbol only if it is one section's. */
    private static ContentChunker.Section merge(ContentChunker.Section first, ContentChunker.Section second) {
        if (isBlank(first)) {
            return new ContentChunker.Section(first.startLine(), second.endLine(), second.headingPath(),
                    second.symbolName(), second.symbolKind());
        }
        if (isBlank(second)) {
            return new ContentChunker.Section(first.startLine(), second.endLine(), first.headingPath(),
                    first.symbolName(), first.symbolKind());
        }
        return new ContentChunker.Section(first.startLine(), second.endLine(),
                commonPath(first.headingPath(), second.headingPath()), null, null);
    }

    private static boolean isBlank(ContentChunker.Section unit) {
        return unit.headingPath() == null && unit.symbolName() == null;
    }

    private static String commonPath(String first, String second) {
        if (first == null || second == null) {
            return null;
        }
        String[] a = first.split(" > ");
        String[] b = second.split(" > ");
        List<String> common = new ArrayList<>();
        for (int i = 0; i < Math.min(a.length, b.length) && a[i].equals(b[i]); i++) {
            common.add(a[i]);
        }
        return common.isEmpty() ? null : String.join(" > ", common);
    }

    private void add(List<GenericTextChunker.TextChunk> chunks, List<String> lines, int start, int end,
                     ContentChunker.Section section) {
        String text = String.join("\n", lines.subList(start - 1, end));
        if (text.isBlank()) {
            return;
        }
        List<GenericTextChunker.TextChunk> parts = text.length() <= targetChars
                ? List.of(new GenericTextChunker.TextChunk(0, 1, end - start + 1, text))
                : generic.chunk(text);
        for (GenericTextChunker.TextChunk part : parts) {
            chunks.add(new GenericTextChunker.TextChunk(chunks.size(), start + part.startLine() - 1,
                    start + part.endLine() - 1, part.content(),
                    section == null ? null : section.headingPath(),
                    section == null ? null : section.symbolName(),
                    section == null ? null : section.symbolKind()));
        }
    }
}
