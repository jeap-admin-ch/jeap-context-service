package ch.admin.bit.jeap.context.domain.search;

import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.SimilarTerm;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.SimilarTerms;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.TermFrequencies;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Typo tolerance: a word of a query that no chunk contains ({@code sequentail}, {@code housekeping}) is replaced with
 * the indexed term it was most likely meant to be ({@code sequential}, {@code housekeeping}), before the keyword search
 * chooses its terms ({@link LexicalTerms}) - a word no chunk contains would otherwise count as the rarest term and be
 * kept, matching nothing.
 * <p>
 * A word that a few chunks contain (at most {@code maxWordChunks}) may be a typo, too - the same typo made once in
 * some file. It is corrected only to a term that many more chunks contain (at least {@code minFrequencyRatio} times as
 * many), and the correction is <em>added</em> to the keyword search: the chunks with the word as written are still
 * found, the ones with the term it was probably meant to be as well. The text the semantic search embeds keeps such a
 * word.
 * <p>
 * Only plain words are corrected: letters only, at least {@value #MIN_WORD_LENGTH} characters, at most
 * {@value #MAX_WORDS} per query. A number, a version or an error code that is not indexed is a real miss, not a typo,
 * and a short word has too many neighbours. The database proposes the stored terms most similar by trigrams
 * ({@link ChunkRetrieval#similarTerms}); trigrams only find candidates, because a swap of two letters in a short word
 * costs many of them ({@code sequentail} and {@code sequential} share less than half). What decides is the edit
 * distance, a swap of two neighbouring letters counting as one edit: at most 1 for a word of up to 8 characters, 2 for
 * a longer one. Of the candidates within it the closest wins, then the most common, then the most similar by trigrams.
 * <p>
 * If the database cannot compare terms by trigrams, or the lookup fails, the query is searched as written, and that is
 * logged - at most once per {@link #LOG_INTERVAL}, so that a degraded search is seen without flooding the log.
 */
public class TypoCorrection {

    public static final int MIN_WORD_LENGTH = 5;
    public static final int MAX_WORD_LENGTH = 64;
    public static final int MAX_WORDS = 4;
    /** Candidates the database proposes per word; the edit distance chooses among them. */
    public static final int CANDIDATES_PER_WORD = 10;
    /** From this length on, a word may be two edits away from the term it was meant to be. */
    static final int LONG_WORD_LENGTH = 9;
    /** How often a search without typo tolerance is logged at most. */
    static final Duration LOG_INTERVAL = Duration.ofMinutes(1);

    private static final Logger log = LoggerFactory.getLogger(TypoCorrection.class);
    private static final Pattern LETTERS = Pattern.compile("\\p{L}+");

    private final ChunkRetrieval retrieval;
    private final int maxWordChunks;
    private final int minFrequencyRatio;
    private final AtomicLong lastLogged = new AtomicLong(System.nanoTime() - LOG_INTERVAL.toNanos() - 1);

    /**
     * @param maxWordChunks     a word that at most this many chunks contain may be a typo
     * @param minFrequencyRatio a word some chunks contain is corrected only to a term at least this many times as
     *                          common
     */
    public TypoCorrection(ChunkRetrieval retrieval, int maxWordChunks, int minFrequencyRatio) {
        this.retrieval = retrieval;
        this.maxWordChunks = maxWordChunks;
        this.minFrequencyRatio = minFrequencyRatio;
    }

    /**
     * @param terms       the terms of the query's keyword search, lower case
     * @param frequencies their frequencies; without any (never counted) nothing is corrected - there is no vocabulary
     * @return the corrections, possibly none
     */
    public Corrections correct(Set<String> terms, TermFrequencies frequencies) {
        if (!frequencies.known()) {
            return Corrections.NONE;
        }
        Set<String> words = rareWords(terms, frequencies, maxWordChunks);
        if (words.isEmpty()) {
            return Corrections.NONE;
        }
        SimilarTerms similar;
        try {
            similar = retrieval.similarTerms(words, maxWordChunks, CANDIDATES_PER_WORD);
        } catch (RuntimeException e) {
            logRateLimited("Typo tolerance failed: the query is searched as written", e);
            return Corrections.NONE;
        }
        if (!similar.available()) {
            logRateLimited("Typo tolerance is not available - pg_trgm or the trigram index of the stored terms is "
                    + "missing: the query is searched as written", null);
            return Corrections.NONE;
        }
        Map<String, SimilarTerm> replacements = new LinkedHashMap<>();
        Map<String, SimilarTerm> additions = new LinkedHashMap<>();
        for (String word : words) {
            int wordChunks = similar.chunksOf(word);
            choose(word, wordChunks, similar.of(word), minFrequencyRatio).ifPresent(term -> {
                if (wordChunks == 0) {
                    replacements.put(word, term);
                } else {
                    additions.put(word, term);
                }
            });
        }
        Corrections corrections = new Corrections(replacements, additions);
        if (!corrections.isEmpty()) {
            log.debug("Corrected query words: replaced {}, added {}", replacements, additions);
        }
        return corrections;
    }

    private void logRateLimited(String message, RuntimeException e) {
        long now = System.nanoTime();
        long last = lastLogged.get();
        if (now - last > LOG_INTERVAL.toNanos() && lastLogged.compareAndSet(last, now)) {
            if (e == null) {
                log.warn(message);
            } else {
                log.warn(message, e);
            }
        }
    }

    /**
     * The words that may be typos: plain words of a sensible length that at most {@code maxWordChunks} chunks contain
     * by the stored frequencies - which leave out rare terms, so the database counts them once more.
     */
    static Set<String> rareWords(Set<String> terms, TermFrequencies frequencies, int maxWordChunks) {
        Set<String> words = new LinkedHashSet<>();
        for (String term : terms) {
            if (words.size() < MAX_WORDS && term.length() >= MIN_WORD_LENGTH && term.length() <= MAX_WORD_LENGTH
                    && LETTERS.matcher(term).matches() && frequencies.of(term) <= maxWordChunks) {
                words.add(term);
            }
        }
        return words;
    }

    /**
     * The candidate a word was most likely meant to be, if one is close enough - and, for a word that some chunks
     * contain, at least {@code minFrequencyRatio} times as common as the word.
     *
     * @param wordChunks the number of chunks containing the word
     */
    static Optional<SimilarTerm> choose(String word, int wordChunks, List<SimilarTerm> candidates,
                                        int minFrequencyRatio) {
        int maxDistance = word.length() >= LONG_WORD_LENGTH ? 2 : 1;
        Map<SimilarTerm, Integer> distances = new HashMap<>();
        candidates.forEach(candidate -> distances.put(candidate, distance(word, candidate.term())));
        return candidates.stream()
                .filter(candidate -> !candidate.term().equals(word) && distances.get(candidate) <= maxDistance)
                .filter(candidate -> wordChunks == 0 || candidate.chunks() >= (long) wordChunks * minFrequencyRatio)
                .min(Comparator.comparingInt((SimilarTerm candidate) -> distances.get(candidate))
                        .thenComparing(SimilarTerm::chunks, Comparator.reverseOrder())
                        .thenComparing(SimilarTerm::similarity, Comparator.reverseOrder())
                        .thenComparing(SimilarTerm::term));
    }

    /**
     * The edit distance of two words - insertions, deletions, substitutions and swaps of two neighbouring letters, each
     * counting one (optimal string alignment).
     */
    static int distance(String a, String b) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) {
            d[i][0] = i;
        }
        for (int j = 0; j <= b.length(); j++) {
            d[0][j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
                }
            }
        }
        return d[a.length()][b.length()];
    }

    /**
     * The corrections of a query's words.
     *
     * @param replacements for each word that no chunk contains, the term it is replaced with
     * @param additions    for each word that a few chunks contain, the term searched for together with it
     */
    public record Corrections(Map<String, SimilarTerm> replacements, Map<String, SimilarTerm> additions) {

        public static final Corrections NONE = new Corrections(Map.of(), Map.of());

        public Corrections {
            replacements = Collections.unmodifiableMap(new LinkedHashMap<>(replacements));
            additions = Collections.unmodifiableMap(new LinkedHashMap<>(additions));
        }

        public boolean isEmpty() {
            return replacements.isEmpty() && additions.isEmpty();
        }

        /** The terms with every replaced word replaced and every addition after its word, in their order. */
        public Set<String> terms(Set<String> terms) {
            Set<String> corrected = new LinkedHashSet<>();
            for (String term : terms) {
                SimilarTerm replacement = replacements.get(term);
                corrected.add(replacement == null ? term : replacement.term());
                SimilarTerm addition = additions.get(term);
                if (addition != null) {
                    corrected.add(addition.term());
                }
            }
            return corrected;
        }

        /** The frequencies, with those of the replacements and additions. */
        public TermFrequencies frequencies(TermFrequencies frequencies) {
            if (isEmpty()) {
                return frequencies;
            }
            Map<String, Integer> all = new HashMap<>(frequencies.frequencies());
            replacements.values().forEach(term -> all.put(term.term(), term.chunks()));
            additions.values().forEach(term -> all.put(term.term(), term.chunks()));
            return new TermFrequencies(frequencies.chunks(), all);
        }

        /**
         * The query with every replaced word replaced where it stands as a word of its own, in any case - the text
         * the semantic search embeds. A word some chunks contain stays as written: it may be meant that way.
         */
        public String text(String query) {
            String corrected = query;
            for (Map.Entry<String, SimilarTerm> replacement : replacements.entrySet()) {
                Pattern word = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(replacement.getKey())
                        + "(?![\\p{L}\\p{N}])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
                corrected = word.matcher(corrected)
                        .replaceAll(Matcher.quoteReplacement(replacement.getValue().term()));
            }
            return corrected;
        }
    }
}
