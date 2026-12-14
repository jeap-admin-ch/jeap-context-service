package ch.admin.bit.jeap.context.domain.search;

import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.TermFrequencies;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class LexicalTermsTest {

    private static final TermFrequencies FREQUENCIES = new TermFrequencies(1000,
            Map.of("jeap", 780, "import", 150, "message", 101, "sequential", 40, "inbox", 60, "declare", 3));

    @Test
    void termsInMoreThanTheShareOfChunks_areLeftOut_andTheRestOrderedRarestFirst() {
        Set<String> selected = LexicalTerms.select(terms("jeap", "message", "sequential", "inbox", "declare",
                "unknownword"), FREQUENCIES, 10, 12);

        // message: 101 of 1000 is more than 10%; a term missing from the statistics is rare
        assertThat(selected).containsExactly("unknownword", "declare", "sequential", "inbox");
    }

    @Test
    void ifEveryTermIsCommon_theTwoRarestAreKept() {
        assertThat(LexicalTerms.select(terms("jeap", "import", "message"), FREQUENCIES, 10, 12))
                .containsExactly("message", "import");
        assertThat(LexicalTerms.select(terms("jeap"), FREQUENCIES, 10, 12)).containsExactly("jeap");
    }

    @Test
    void atMostTheMaximum_areKept_wordsBeforeNumbers() {
        Set<String> many = terms(IntStream.range(0, 30).mapToObj(i -> "word" + (char) ('a' + i % 26) + i)
                .toArray(String[]::new));
        assertThat(LexicalTerms.select(many, FREQUENCIES, 10, 12)).hasSize(12);

        assertThat(LexicalTerms.select(terms("139", "2026", "kafkalistenercontainerfactory", "startconsumer"),
                FREQUENCIES, 10, 3)).containsExactly("kafkalistenercontainerfactory", "startconsumer", "139");
    }

    @Test
    void withoutFrequencies_onlyTheMaximumApplies_inTheOrderOfTheQuery() {
        assertThat(LexicalTerms.select(terms("jeap", "123", "message", "inbox"), TermFrequencies.UNKNOWN, 10, 3))
                .containsExactly("jeap", "message", "inbox");
    }

    @Test
    void aHundredPercent_keepsEveryTerm() {
        assertThat(LexicalTerms.select(terms("jeap", "import", "message"), FREQUENCIES, 100, 12))
                .containsExactlyInAnyOrder("jeap", "import", "message");
        assertThat(LexicalTerms.isCommon(1000, 1000, 100)).isFalse();
        assertThat(LexicalTerms.isCommon(101, 1000, 10)).isTrue();
        assertThat(LexicalTerms.isCommon(100, 1000, 10)).isFalse();
    }

    private static Set<String> terms(String... terms) {
        return List.of(terms).stream().collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
