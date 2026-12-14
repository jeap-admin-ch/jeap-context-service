package ch.admin.bit.jeap.context.domain.search;

import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.TermFrequencies;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Chooses the terms of the keyword search by how rare they are.
 * <p>
 * The keyword search ranks the chunks matching any of its terms by PostgreSQL's cover density, which knows nothing of
 * how common a term is. A term that most chunks contain - {@code jeap} in an index of jEAP repositories, in nearly
 * every path - makes the search match nearly everything and rank chunks for how often they repeat it; the terms of a
 * pasted stack trace matched 93% of all chunks and took seconds. So:
 * <ul>
 *     <li>a term that more than {@code commonTermPercent} of the indexed chunks contain is left out; if all are that
 *     common, the {@value #KEPT_WHEN_ALL_COMMON} rarest are kept,</li>
 *     <li>at most {@code maxTerms} terms are kept, the rarest first. Numbers come after words: in a pasted log, line
 *     numbers, times and ports are rare, but rarely what someone looks for.</li>
 * </ul>
 * Without term frequencies (before they were first computed) only the upper bound applies, in the order of the query.
 */
public final class LexicalTerms {

    /** How many of the rarest terms are kept when every term of a query is common. */
    public static final int KEPT_WHEN_ALL_COMMON = 2;

    private LexicalTerms() {
    }

    /**
     * @param terms             the terms of the query, in its order
     * @param frequencies       how many chunks contain each term
     * @param commonTermPercent a term in more than this percentage of the chunks is common
     * @param maxTerms          upper bound of the terms returned
     * @return the terms to search for, the rarest first
     */
    public static Set<String> select(Set<String> terms, TermFrequencies frequencies, int commonTermPercent,
                                     int maxTerms) {
        List<String> ordered = new ArrayList<>(terms);
        Comparator<String> numbersLast = Comparator.comparing(LexicalTerms::isNumber);
        if (!frequencies.known()) {
            ordered.sort(numbersLast);
            return new LinkedHashSet<>(ordered.subList(0, Math.min(maxTerms, ordered.size())));
        }
        Comparator<String> rarestFirst = numbersLast.thenComparingInt(frequencies::of);
        List<String> kept = new ArrayList<>(ordered.stream()
                .filter(term -> !isCommon(frequencies.of(term), frequencies.chunks(), commonTermPercent))
                .toList());
        if (kept.isEmpty()) {
            ordered.sort(rarestFirst);
            kept.addAll(ordered.subList(0, Math.min(KEPT_WHEN_ALL_COMMON, ordered.size())));
        }
        // a stable sort: terms equally rare stay in the order of the query
        kept.sort(rarestFirst);
        return new LinkedHashSet<>(kept.subList(0, Math.min(maxTerms, kept.size())));
    }

    static boolean isCommon(int frequency, int chunks, int commonTermPercent) {
        return (long) frequency * 100 > (long) chunks * commonTermPercent;
    }

    private static boolean isNumber(String term) {
        return term.chars().allMatch(Character::isDigit);
    }
}
