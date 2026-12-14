package ch.admin.bit.jeap.context.domain.search;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.catalog.RepositoryCatalog;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.ExactMatches;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.SimilarTerm;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.SimilarTerms;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.TermFrequencies;
import ch.admin.bit.jeap.context.domain.port.IndexingMetrics;
import ch.admin.bit.jeap.context.domain.port.SearchFilters;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TypoCorrectionTest {

    private static final int MAX_WORD_CHUNKS = 3;
    private static final int MIN_RATIO = 20;
    private static final TermFrequencies FREQUENCIES = new TermFrequencies(1000,
            Map.of("sequential", 40, "inbox", 60, "housekeeping", 12, "message", 90));

    private final ChunkRetrieval retrieval = mock(ChunkRetrieval.class);
    private final TypoCorrection correction = new TypoCorrection(retrieval, MAX_WORD_CHUNKS, MIN_RATIO);

    @Test
    void distance_countsASwapOfNeighbouringLettersAsOneEdit() {
        assertThat(TypoCorrection.distance("sequentail", "sequential")).isEqualTo(1);
        assertThat(TypoCorrection.distance("idempotnet", "idempotent")).isEqualTo(1);
        assertThat(TypoCorrection.distance("housekeping", "housekeeping")).isEqualTo(1);
        assertThat(TypoCorrection.distance("konfiguriere", "konfiguration")).isEqualTo(5);
        assertThat(TypoCorrection.distance("label", "label")).isZero();
        assertThat(TypoCorrection.distance("", "abc")).isEqualTo(3);
    }

    @Test
    void onlyPlainWords_inAtMostAFewChunks_mayBeTypos() {
        Set<String> words = TypoCorrection.rareWords(terms("sequentail", "inbox", "housekeping", "teh", "08s02",
                "log4j", "sequential"), FREQUENCIES, MAX_WORD_CHUNKS);

        // inbox and sequential are common, teh is too short, 08s02 and log4j have digits
        assertThat(words).containsExactly("sequentail", "housekeping");
    }

    @Test
    void atMostFourWords_areCorrectedPerQuery() {
        Set<String> words = TypoCorrection.rareWords(terms("aaaaab", "bbbbbc", "cccccd", "ddddde", "eeeeef"),
                FREQUENCIES, MAX_WORD_CHUNKS);

        assertThat(words).hasSize(TypoCorrection.MAX_WORDS);
    }

    @Test
    void theClosestCandidateWins_thenTheMostCommon_thenTheMostSimilar() {
        SimilarTerm sequence = new SimilarTerm("sequence", 300, 0.43);
        SimilarTerm sequential = new SimilarTerm("sequential", 40, 0.47);
        SimilarTerm sequentials = new SimilarTerm("sequentials", 900, 0.5);

        // two edits are allowed for a long word, but one edit is closer
        assertThat(TypoCorrection.choose("sequentail", 0, List.of(sequence, sequentials, sequential), MIN_RATIO))
                .contains(sequential);

        SimilarTerm labels = new SimilarTerm("labels", 10, 0.6);
        SimilarTerm label = new SimilarTerm("label", 80, 0.5);
        assertThat(TypoCorrection.choose("labell", 0, List.of(labels, label), MIN_RATIO)).contains(label);

        SimilarTerm first = new SimilarTerm("printer", 5, 0.4);
        SimilarTerm second = new SimilarTerm("printex", 5, 0.5);
        assertThat(TypoCorrection.choose("printez", 0, List.of(first, second), MIN_RATIO)).contains(second);
    }

    @Test
    void aShortWord_mayBeOneEditAway_aLongOneTwo() {
        SimilarTerm barcode = new SimilarTerm("barcode", 20, 0.33);
        assertThat(TypoCorrection.choose("barcdoe", 0, List.of(barcode), MIN_RATIO)).isPresent();
        assertThat(TypoCorrection.choose("barcdoex", 0, List.of(barcode), MIN_RATIO)).isEmpty();
        assertThat(TypoCorrection.choose("konfiguriere", 0, List.of(new SimilarTerm("konfiguration", 20, 0.42)),
                MIN_RATIO)).isEmpty();
        assertThat(TypoCorrection.choose("sequentaill", 0, List.of(new SimilarTerm("sequential", 20, 0.4)),
                MIN_RATIO)).isPresent();
    }

    @Test
    void aRareWord_isCorrected_onlyToATermMuchMoreCommonThanItself() {
        // two chunks contain sequentail: sequential has to be in at least 40
        assertThat(TypoCorrection.choose("sequentail", 2, List.of(new SimilarTerm("sequential", 40, 0.47)),
                MIN_RATIO)).isPresent();
        assertThat(TypoCorrection.choose("sequentail", 2, List.of(new SimilarTerm("sequential", 39, 0.47)),
                MIN_RATIO)).isEmpty();
        // a word no chunk contains needs no ratio: any stored term is more common
        assertThat(TypoCorrection.choose("sequentail", 0, List.of(new SimilarTerm("sequential", 5, 0.47)),
                MIN_RATIO)).isPresent();
    }

    @Test
    void correct_addsTheCorrectionOfARareWord_toTheWord_withAMuchMoreCommonNeighbour() {
        when(retrieval.similarTerms(any(), anyInt(), anyInt())).thenReturn(new SimilarTerms(true,
                Map.of("sequentail", List.of(new SimilarTerm("sequential", 40, 0.47))), Map.of("sequentail", 1)));

        TypoCorrection.Corrections corrections = correction.correct(terms("sequentail", "inbox"), FREQUENCIES);

        assertThat(corrections.replacements()).isEmpty();
        assertThat(corrections.additions()).containsOnlyKeys("sequentail");
        assertThat(corrections.terms(terms("sequentail", "inbox")))
                .containsExactly("sequentail", "sequential", "inbox");
        assertThat(corrections.frequencies(FREQUENCIES).of("sequential")).isEqualTo(40);
        // the embedded text keeps a word that some chunks contain: it may be meant as written
        assertThat(corrections.text("sequentail inbox")).isEqualTo("sequentail inbox");
        verify(retrieval).similarTerms(any(), eq(MAX_WORD_CHUNKS), anyInt());
    }

    @Test
    void correct_leavesARareWord_withASimilarlyRareNeighbour() {
        // three chunks contain labelz, labels only ten: no evidence that labelz is the typo
        when(retrieval.similarTerms(any(), anyInt(), anyInt())).thenReturn(new SimilarTerms(true,
                Map.of("labelz", List.of(new SimilarTerm("labels", 10, 0.5))), Map.of("labelz", 3)));

        assertThat(correction.correct(terms("labelz"), FREQUENCIES).isEmpty()).isTrue();
    }

    @Test
    void correct_replacesAWordNoChunkContains() {
        when(retrieval.similarTerms(any(), anyInt(), anyInt())).thenReturn(new SimilarTerms(true,
                Map.of("idempotnet", List.of(new SimilarTerm("idempotent", 6, 0.47))), Map.of("idempotnet", 0)));

        TypoCorrection.Corrections corrections = correction.correct(terms("idempotnet", "handler"), FREQUENCIES);

        assertThat(corrections.additions()).isEmpty();
        assertThat(corrections.terms(terms("idempotnet", "handler"))).containsExactly("idempotent", "handler");
        assertThat(corrections.text("Idempotnet handler")).isEqualTo("idempotent handler");
    }

    @Test
    void correct_leavesARareSpecialistTerm_withoutACloseCommonNeighbour() {
        // two chunks name the Swiss customs system passar; the closest stored terms are more than one edit away
        when(retrieval.similarTerms(any(), anyInt(), anyInt())).thenReturn(new SimilarTerms(true,
                Map.of("passar", List.of(new SimilarTerm("passwords", 300, 0.36), new SimilarTerm("pass", 900, 0.4))),
                Map.of("passar", 2)));

        assertThat(correction.correct(terms("passar"), FREQUENCIES).isEmpty()).isTrue();
    }

    @Test
    void correct_searchesAsWritten_whenTheLookupFails() {
        when(retrieval.similarTerms(any(), anyInt(), anyInt())).thenThrow(new IllegalStateException("database down"));

        assertThat(correction.correct(terms("sequentail"), FREQUENCIES).isEmpty()).isTrue();
        // logged at most once a minute; a second failure does not throw either
        assertThat(correction.correct(terms("sequentail"), FREQUENCIES).isEmpty()).isTrue();
    }

    @Test
    void correct_replacesTheUnknownWords_withTheirCandidates_andAsksOnlyForThose() {
        when(retrieval.similarTerms(any(), anyInt(), anyInt())).thenReturn(new SimilarTerms(true, Map.of(
                "sequentail", List.of(new SimilarTerm("sequential", 40, 0.47)),
                "housekeping", List.of(new SimilarTerm("housekeeping", 12, 0.79)))));

        TypoCorrection.Corrections corrections = correction.correct(terms("sequentail", "inbox", "housekeping"),
                FREQUENCIES);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<String>> asked = ArgumentCaptor.forClass(Set.class);
        verify(retrieval).similarTerms(asked.capture(), anyInt(), anyInt());
        assertThat(asked.getValue()).containsExactly("sequentail", "housekeping");
        assertThat(corrections.terms(terms("sequentail", "inbox", "housekeping")))
                .containsExactly("sequential", "inbox", "housekeeping");
        assertThat(corrections.frequencies(FREQUENCIES).of("housekeeping")).isEqualTo(12);
        assertThat(corrections.text("Sequentail inbox housekeping, housekeping-and-metrics"))
                .isEqualTo("sequential inbox housekeeping, housekeeping-and-metrics");
    }

    @Test
    void aCorrection_alreadyInTheQuery_isOneTerm() {
        when(retrieval.similarTerms(any(), anyInt(), anyInt())).thenReturn(new SimilarTerms(true, Map.of(
                "sequentail", List.of(new SimilarTerm("sequential", 40, 0.47)))));

        TypoCorrection.Corrections corrections = correction.correct(terms("sequentail", "sequential"), FREQUENCIES);

        assertThat(corrections.terms(terms("sequentail", "sequential"))).containsExactly("sequential");
    }

    @Test
    void nothingIsCorrected_withoutTermFrequencies_withoutUnknownWords_orWithoutTrigramSimilarity() {
        assertThat(correction.correct(terms("sequentail"), TermFrequencies.UNKNOWN).isEmpty()).isTrue();
        assertThat(correction.correct(terms("sequential", "inbox"), FREQUENCIES).isEmpty()).isTrue();
        verify(retrieval, never()).similarTerms(any(), anyInt(), anyInt());

        when(retrieval.similarTerms(any(), anyInt(), anyInt())).thenReturn(SimilarTerms.UNAVAILABLE);
        TypoCorrection.Corrections corrections = correction.correct(terms("sequentail"), FREQUENCIES);
        assertThat(corrections.isEmpty()).isTrue();
        assertThat(corrections.text("sequentail inbox")).isEqualTo("sequentail inbox");
    }

    @Test
    void search_usesTheCorrectedTerms_forTheKeywordAndSemanticSearch_butNotForTheNamedFiles() {
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        when(embeddingModel.embed(anyString())).thenReturn(new float[]{1f});
        when(retrieval.termFrequencies(any())).thenReturn(FREQUENCIES);
        when(retrieval.similarTerms(any(), anyInt(), anyInt())).thenReturn(new SimilarTerms(true, Map.of(
                "sequentailinbox", List.of(new SimilarTerm("sequentialinbox", 30, 0.7)))));
        when(retrieval.exactIdentifiers(any(), any(), anyInt())).thenReturn(ExactMatches.NONE);
        HybridSearchService service = new HybridSearchService(retrieval, embeddingModel, mock(IndexingMetrics.class),
                properties(true), new RepositoryCatalog(properties(true), null, null, null, null));

        // with test code, so that the keyword search and the exact match run once: no hint about left-out tests
        service.search("SequentailInbox", filters(), true, 5);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<String>> lexical = ArgumentCaptor.forClass(Set.class);
        verify(retrieval).lexical(lexical.capture(), any(), anyInt());
        assertThat(lexical.getValue()).contains("sequentialinbox").doesNotContain("sequentailinbox");
        verify(embeddingModel).embed("sequentialinbox");
        ArgumentCaptor<ChunkRetrieval.NamedFiles> named = ArgumentCaptor.forClass(ChunkRetrieval.NamedFiles.class);
        verify(retrieval).exactIdentifiers(named.capture(), any(), anyInt());
        assertThat(named.getValue().identifiers()).containsExactly("sequentailinbox");
    }

    @Test
    void search_withTypoToleranceOff_asksForNoCandidates() {
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        when(embeddingModel.embed(anyString())).thenReturn(new float[]{1f});
        when(retrieval.termFrequencies(any())).thenReturn(FREQUENCIES);
        HybridSearchService service = new HybridSearchService(retrieval, embeddingModel, mock(IndexingMetrics.class),
                properties(false), new RepositoryCatalog(properties(false), null, null, null, null));

        service.search("sequentail inbox", filters(), 5);

        verify(retrieval, never()).similarTerms(any(), anyInt(), anyInt());
        verify(embeddingModel).embed("sequentail inbox");
    }

    private static IndexingProperties properties(boolean typoTolerance) {
        Map<String, String> settings = new HashMap<>();
        settings.put("jeap.context.repositories[0].id", "repo");
        settings.put("jeap.context.repositories[0].uri", "https://example.org/repo.git");
        settings.put("jeap.context.search.typo-tolerance", Boolean.toString(typoTolerance));
        return new Binder(new MapConfigurationPropertySource(settings))
                .bindOrCreate("jeap.context", IndexingProperties.class);
    }

    private static SearchFilters filters() {
        return new SearchFilters(List.of("repo"), null, null, null, null);
    }

    private static Set<String> terms(String... terms) {
        return new LinkedHashSet<>(List.of(terms));
    }
}
