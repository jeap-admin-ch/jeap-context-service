package ch.admin.bit.jeap.context.domain.search;

import ch.admin.bit.jeap.context.domain.port.SearchHit;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class ReciprocalRankFusionTest {

    private static final UUID A = UUID.randomUUID();
    private static final UUID B = UUID.randomUUID();
    private static final UUID C = UUID.randomUUID();

    @Test
    void chunkFoundByBothPaths_ranksFirst_andAppearsOnce_withBothScores() {
        List<SearchHit> fused = ReciprocalRankFusion.fuse(
                List.of(hit(A, "a", 0.9), hit(B, "b", 0.8)),
                List.of(hit(C, "c", 3.0), hit(B, "b", 2.0)),
                10);

        assertThat(fused).extracting(SearchHit::chunkId).containsExactly(B, A, C);
        SearchHit b = fused.getFirst();
        assertThat(b.score()).isCloseTo(1.0 / 62 + 1.0 / 62, within(1e-12));
        assertThat(b.vectorScore()).isEqualTo(0.8);
        assertThat(b.keywordScore()).isEqualTo(2.0);
        assertThat(fused.get(1).keywordScore()).isNull();
        assertThat(fused.get(2).vectorScore()).isNull();
    }

    @Test
    void equalScores_areOrderedByPath_andTheLimitApplies() {
        List<SearchHit> fused = ReciprocalRankFusion.fuse(List.of(hit(A, "z", 1)), List.of(hit(B, "a", 1)), 1);

        assertThat(fused).extracting(SearchHit::path).containsExactly("a");
    }

    @Test
    void exactIdentifierMatch_isAThirdVote_thatLiftsTheClassAboveTheDocumentsExplainingIt() {
        // the documentation is found by both paths, the class only by keyword search and as exact identifier
        List<SearchHit> fused = ReciprocalRankFusion.fuse(
                List.of(hit(A, "docs/crypto.md", 0.6)),
                List.of(hit(A, "docs/crypto.md", 3.0), hit(B, "src/KeyReferenceCryptoService.java", 2.0)),
                List.of(hit(B, "src/KeyReferenceCryptoService.java", 1.4)),
                10);

        assertThat(fused).extracting(SearchHit::chunkId).containsExactly(B, A);
        assertThat(fused.getFirst().keywordScore()).isEqualTo(2.0);
    }

    @Test
    void aDocumentMentioningTheIdentifier_doesNotOutrankTheFileNamedAfterIt() {
        // worst case: the documentation is first in both other paths and mentions the class, the class is only
        // second by keyword
        List<SearchHit> fused = ReciprocalRankFusion.fuse(
                List.of(hit(A, "docs/crypto.md", 0.6)),
                List.of(hit(A, "docs/crypto.md", 3.0), hit(B, "src/KeyReferenceCryptoService.java", 2.0)),
                List.of(hit(B, "src/KeyReferenceCryptoService.java", 1.4)),
                List.of(hit(A, "docs/crypto.md", 3.0)),
                10);

        assertThat(fused).extracting(SearchHit::chunkId).containsExactly(B, A);
        assertThat(fused.get(1).score()).isCloseTo(2.0 / 61 + ReciprocalRankFusion.MENTION_WEIGHT / 62,
                within(1e-12));
    }

    @Test
    void withoutANamedFile_aChunkMentioningTheIdentifier_countsLikeANamedFile() {
        // SPRING_PROFILES_ACTIVE names no file: the README mentioning it beats the chunks repeating its parts
        List<SearchHit> fused = ReciprocalRankFusion.fuse(
                List.of(hit(A, "docs/spring.md", 0.6), hit(B, "docs/profiles.md", 0.5)),
                List.of(hit(A, "docs/spring.md", 3.0), hit(B, "docs/profiles.md", 2.0), hit(C, "README.md", 1.0)),
                List.of(),
                List.of(hit(C, "README.md", 1.0)),
                10);

        assertThat(fused).extracting(SearchHit::chunkId).containsExactly(C, A, B);
        assertThat(fused.getFirst().score()).isCloseTo(1.0 / 63 + ReciprocalRankFusion.EXACT_WEIGHT / 61,
                within(1e-12));
    }

    @Test
    void inASentence_aChunkMentioningAnIdentifier_countsLessEvenWithoutANamedFile() {
        assertThat(ReciprocalRankFusion.mentionWeight(false, false)).isEqualTo(ReciprocalRankFusion.EXACT_WEIGHT);
        assertThat(ReciprocalRankFusion.mentionWeight(true, false)).isEqualTo(ReciprocalRankFusion.MENTION_WEIGHT);
        assertThat(ReciprocalRankFusion.mentionWeight(false, true)).isEqualTo(ReciprocalRankFusion.MENTION_WEIGHT);

        List<SearchHit> fused = ReciprocalRankFusion.fuse(new ReciprocalRankFusion.Lists(
                List.of(hit(A, "docs/answer.md", 0.6)), List.of(hit(A, "docs/answer.md", 3.0)), List.of(),
                List.of(hit(C, "README.md", 1.0)), ReciprocalRankFusion.mentionWeight(false, true), List.of(),
                List.of()), 10);

        assertThat(fused).extracting(SearchHit::chunkId).containsExactly(A, C);
        assertThat(fused.get(1).score()).isCloseTo(ReciprocalRankFusion.MENTION_WEIGHT / 61, within(1e-12));
    }

    @Test
    void theSearchesRestrictedToANamedRepository_liftItsChunks_withoutRemovingOthers() {
        SearchHit other = hit(A, "other/README.md", 0.7);
        SearchHit named = new SearchHit(B, "named-repo", "sha", "src/Store.java", 1, 2, "java", "java", "source",
                "generic", null, null, "store", 0.6, null, null);
        List<SearchHit> fused = ReciprocalRankFusion.fuse(new ReciprocalRankFusion.Lists(
                List.of(other, named), List.of(), List.of(), List.of(), ReciprocalRankFusion.EXACT_WEIGHT,
                List.of(named), List.of(named.withScores(1.5, null, null))), 10);

        assertThat(fused).extracting(SearchHit::chunkId).containsExactly(B, A);
        assertThat(fused.getFirst().score()).isCloseTo(1.0 / 62 + 1.0 / 61 + 1.0 / 61, within(1e-12));
        assertThat(fused.getFirst().vectorScore()).isEqualTo(0.6);
        assertThat(fused.getFirst().keywordScore()).isEqualTo(1.5);
    }

    @Test
    void oneFile_takesAtMostTwoPlaces_whileThereAreOthers() {
        List<SearchHit> semantic = List.of(hit(UUID.randomUUID(), "Big.java", 0.9),
                hit(UUID.randomUUID(), "Big.java", 0.8), hit(UUID.randomUUID(), "Big.java", 0.7),
                hit(UUID.randomUUID(), "Big.java", 0.6), hit(UUID.randomUUID(), "Other.java", 0.5));

        assertThat(ReciprocalRankFusion.fuse(semantic, List.of(), 3)).extracting(SearchHit::path)
                .containsExactly("Big.java", "Big.java", "Other.java");
        // what was moved down fills the results when there is nothing else
        List<SearchHit> five = ReciprocalRankFusion.fuse(semantic, List.of(), 5);
        assertThat(five).extracting(SearchHit::path)
                .containsExactly("Big.java", "Big.java", "Other.java", "Big.java", "Big.java");
        assertThat(five.get(3).chunkId()).isEqualTo(semantic.get(2).chunkId());
        // the same path in another repository is another file
        SearchHit elsewhere = new SearchHit(C, "other-repo", "sha", "Big.java", 1, 2, "java", "java", "source",
                "generic", null, null, "elsewhere", 0.1, null, null);
        assertThat(ReciprocalRankFusion.fuse(List.of(semantic.get(0), semantic.get(1), semantic.get(2), elsewhere),
                List.of(), 3)).extracting(SearchHit::repositoryId).containsExactly("repo", "repo", "other-repo");
    }

    @Test
    void identicalContent_isListedOnce_whileThereAreOthers() {
        SearchHit first = new SearchHit(A, "repo-a", "sha", "README.md", 1, 2, "markdown", "md", "documentation",
                "markdown", null, null, "# Same README", 0.9, null, null);
        SearchHit copy = new SearchHit(B, "repo-b", "sha", "README.md", 1, 2, "markdown", "md", "documentation",
                "markdown", null, null, "# Same README", 0.8, null, null);
        SearchHit other = hit(C, "docs/other.md", 0.7);

        assertThat(ReciprocalRankFusion.fuse(List.of(first, copy, other), List.of(), 2))
                .extracting(SearchHit::chunkId).containsExactly(A, C);
        assertThat(ReciprocalRankFusion.fuse(List.of(first, copy, other), List.of(), 3))
                .extracting(SearchHit::chunkId).containsExactly(A, C, B);
    }

    private static SearchHit hit(UUID id, String path, double score) {
        return new SearchHit(id, "repo", "sha", path, 1, 2, "java", "java", "source", "generic", null, null,
                "content of " + id, score, null, null);
    }
}
