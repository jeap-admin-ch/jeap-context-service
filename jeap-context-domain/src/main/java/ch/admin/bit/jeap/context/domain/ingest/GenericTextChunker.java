package ch.admin.bit.jeap.context.domain.ingest;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits any text into chunks of about a target size, at line boundaries, with a small overlap so that a statement
 * cut at a boundary is still found whole in one of the two chunks. Works for every text file, which is why it is the
 * strategy of every file no structure-aware {@link ContentChunker} handles, the fallback when one fails, and how an
 * oversized section of a structured file is split.
 */
public final class GenericTextChunker {

    public static final String STRATEGY = "generic";

    private final int targetChars;
    private final int overlapChars;

    public GenericTextChunker(int targetChars) {
        this.targetChars = targetChars;
        this.overlapChars = targetChars / 10;
    }

    /**
     * @param index       position of the chunk in its file, from 0
     * @param startLine   first line, 1-based
     * @param endLine     last line, 1-based and inclusive
     * @param content     the lines, joined with {@code \n}
     * @param headingPath where in the file's structure the chunk is ({@code OrderController > findOrderById},
     *                    {@code Deployment > Rolling out}), if the file was chunked by structure
     * @param symbolName  the declaration, heading, key or block the chunk is, if any
     * @param symbolKind  what kind of thing {@code symbolName} is ({@code method}, {@code heading}, {@code resource})
     */
    public record TextChunk(int index, int startLine, int endLine, String content, String headingPath,
                            String symbolName, String symbolKind) {

        public TextChunk(int index, int startLine, int endLine, String content) {
            this(index, startLine, endLine, content, null, null, null);
        }
    }

    public List<TextChunk> chunk(String text) {
        List<String> lines = lines(text);
        List<TextChunk> chunks = new ArrayList<>();
        int start = 0;
        while (start < lines.size()) {
            String line = lines.get(start);
            if (line.length() > targetChars) {
                // a single line longer than a chunk (minified, generated, data): split it without overlap
                for (int from = 0; from < line.length(); from += targetChars) {
                    add(chunks, start + 1, start + 1, line.substring(from, Math.min(line.length(), from + targetChars)));
                }
                start++;
                continue;
            }
            int end = start;
            int size = line.length();
            while (end + 1 < lines.size() && lines.get(end + 1).length() <= targetChars
                    && size + 1 + lines.get(end + 1).length() <= targetChars) {
                end++;
                size += 1 + lines.get(end).length();
            }
            add(chunks, start + 1, end + 1, String.join("\n", lines.subList(start, end + 1)));
            if (end + 1 >= lines.size()) {
                break;
            }
            start = nextStart(lines, start, end);
        }
        return chunks;
    }

    /** Starts the next chunk with the last lines of this one, as many as fit into the overlap, but always moves on. */
    private int nextStart(List<String> lines, int start, int end) {
        int next = end + 1;
        int overlap = 0;
        while (next - 1 > start && overlap + lines.get(next - 1).length() + 1 <= overlapChars) {
            next--;
            overlap += lines.get(next).length() + 1;
        }
        return next;
    }

    private static void add(List<TextChunk> chunks, int startLine, int endLine, String content) {
        if (!content.isBlank()) {
            chunks.add(new TextChunk(chunks.size(), startLine, endLine, content));
        }
    }

    /** The lines of a text without their terminators; a final line terminator does not start another line. */
    public static List<String> lines(String text) {
        List<String> lines = new ArrayList<>(List.of(text.split("\r?\n", -1)));
        if (!lines.isEmpty() && lines.getLast().isEmpty()) {
            lines.removeLast();
        }
        return lines;
    }

    /** The number of lines of a text, counted like {@link #lines(String)}. */
    public static int lineCount(String text) {
        return lines(text).size();
    }
}
