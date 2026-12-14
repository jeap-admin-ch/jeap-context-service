package ch.admin.bit.jeap.context.domain.ingest;

import ch.admin.bit.jeap.context.domain.ingest.structure.HclChunker;
import ch.admin.bit.jeap.context.domain.ingest.structure.MarkdownChunker;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ChunkingStrategiesTest {

    private final ChunkingStrategies strategies =
            new ChunkingStrategies(List.of(new MarkdownChunker(), new HclChunker()), 200);

    @Test
    void structuredFile_isChunkedBySection_coveringEveryLine() {
        String text = "Preamble\n# One\nfirst\n# Two\n" + "line of section two\n".repeat(20);

        ChunkingStrategies.ChunkedFile file = strategies.chunk(FileClassifier.classify("README.md"), text);

        assertThat(file.strategy()).isEqualTo("markdown");
        assertThat(file.fallback()).isFalse();
        // the preamble and the small first section fit together; the preamble has no path, so "One" is kept
        assertThat(file.chunks().getFirst()).isEqualTo(new GenericTextChunker.TextChunk(0, 1, 3,
                "Preamble\n# One\nfirst", "One", "One", "heading"));
        // the long section is split, every part keeps its heading
        assertThat(file.chunks().subList(1, file.chunks().size()))
                .hasSizeGreaterThan(1)
                .allSatisfy(chunk -> assertThat(chunk.headingPath()).isEqualTo("Two"));
        assertThat(file.chunks().getLast().endLine()).isEqualTo(24);
        assertThat(file.chunks()).extracting(GenericTextChunker.TextChunk::index)
                .containsExactlyElementsOf(java.util.stream.IntStream.range(0, file.chunks().size()).boxed().toList());
    }

    @Test
    void smallSections_areMergedUnderTheirCommonPath() {
        String text = "# Guide\n## Install\nrun it\n## Configure\nset it\n";

        ChunkingStrategies.ChunkedFile file = strategies.chunk(FileClassifier.classify("guide.md"), text);

        assertThat(file.chunks()).containsExactly(new GenericTextChunker.TextChunk(0, 1, 5,
                "# Guide\n## Install\nrun it\n## Configure\nset it", "Guide", null, null));
    }

    @Test
    void unparseableFile_fallsBackToGeneric_andSaysSo() {
        ChunkingStrategies.ChunkedFile file = strategies.chunk(FileClassifier.classify("main.tf"),
                "resource \"a\" \"b\" {\n  never closed\n");

        assertThat(file.strategy()).isEqualTo("generic");
        assertThat(file.fallback()).isTrue();
        assertThat(file.chunks()).hasSize(1);
    }

    @Test
    void fileWithoutStructure_isGeneric_withoutCountingAFallback() {
        ChunkingStrategies.ChunkedFile file = strategies.chunk(FileClassifier.classify("NOTES.md"), "no headings\n");

        assertThat(file.strategy()).isEqualTo("generic");
        assertThat(file.fallback()).isFalse();
    }

    @Test
    void fingerprint_namesSizeAndStrategyVersions() {
        assertThat(strategies.fingerprint()).isEqualTo("size=200;generic=1;hcl=1;markdown=1");
    }
}
