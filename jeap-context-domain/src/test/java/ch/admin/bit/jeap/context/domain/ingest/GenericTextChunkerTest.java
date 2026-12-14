package ch.admin.bit.jeap.context.domain.ingest;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class GenericTextChunkerTest {

    private final GenericTextChunker chunker = new GenericTextChunker(100);

    @Test
    void smallText_isOneChunk_withItsLineRange() {
        List<GenericTextChunker.TextChunk> chunks = chunker.chunk("first\nsecond\nthird\n");

        assertThat(chunks).containsExactly(new GenericTextChunker.TextChunk(0, 1, 3, "first\nsecond\nthird"));
    }

    @Test
    void longText_isSplitAtLineBoundaries_withinTheTargetSize_andOverlaps() {
        String text = IntStream.rangeClosed(1, 40).mapToObj(i -> "line number %02d".formatted(i))
                .collect(Collectors.joining("\n"));

        List<GenericTextChunker.TextChunk> chunks = chunker.chunk(text);

        assertThat(chunks).hasSizeGreaterThan(5);
        assertThat(chunks).allSatisfy(chunk -> assertThat(chunk.content().length()).isLessThanOrEqualTo(100));
        assertThat(chunks.getFirst().startLine()).isEqualTo(1);
        assertThat(chunks.getLast().endLine()).isEqualTo(40);
        for (int i = 1; i < chunks.size(); i++) {
            GenericTextChunker.TextChunk previous = chunks.get(i - 1);
            GenericTextChunker.TextChunk chunk = chunks.get(i);
            // every line is covered, and consecutive chunks share a line at most as overlap
            assertThat(chunk.startLine()).isBetween(previous.startLine() + 1, previous.endLine() + 1);
            assertThat(chunk.index()).isEqualTo(i);
        }
    }

    @Test
    void contentAndLines_match() {
        String text = "a\nb\nc\nd\ne\nf\ng\nh\ni\nj\nk\nl\nm\nn\no\np\nq\nr\ns\nt\nu\nv\nw\nx\ny\nz\n".repeat(5);
        List<String> lines = GenericTextChunker.lines(text);

        for (GenericTextChunker.TextChunk chunk : chunker.chunk(text)) {
            assertThat(chunk.content())
                    .isEqualTo(String.join("\n", lines.subList(chunk.startLine() - 1, chunk.endLine())));
        }
    }

    @Test
    void lineLongerThanAChunk_isSplit_andKeepsItsLineNumber() {
        List<GenericTextChunker.TextChunk> chunks = chunker.chunk("short\n" + "x".repeat(250) + "\nend");

        assertThat(chunks).extracting(GenericTextChunker.TextChunk::startLine).containsExactly(1, 2, 2, 2, 3);
        assertThat(chunks.get(1).content()).hasSize(100);
        assertThat(chunks.get(3).content()).hasSize(50);
    }

    @Test
    void crlfAndBlankText() {
        assertThat(chunker.chunk("one\r\ntwo\r\n")).containsExactly(new GenericTextChunker.TextChunk(0, 1, 2, "one\ntwo"));
        assertThat(chunker.chunk("  \n\n ")).isEmpty();
        assertThat(chunker.chunk("")).isEmpty();
        assertThat(GenericTextChunker.lineCount("one\ntwo\n")).isEqualTo(2);
        assertThat(GenericTextChunker.lineCount("one\ntwo")).isEqualTo(2);
    }
}
