package ch.admin.bit.jeap.context.domain.port;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The retrieval paths over the chunks of the active revisions. All apply the same {@link SearchFilters}, so a filter
 * can never restrict one path and not the other.
 */
public interface ChunkRetrieval {

    /** The chunks most similar to the query vector, most similar first; the score is the cosine similarity. */
    List<SearchHit> semantic(float[] queryVector, SearchFilters filters, int limit);

    /**
     * The chunks matching any of the terms, best text rank first. Terms are lower-case runs of letters and digits
     * (see {@code IdentifierTerms}).
     */
    List<SearchHit> lexical(Set<String> terms, SearchFilters filters, int limit);

    /**
     * An identifier that more chunks than this mention is no evidence of what a query looks for - a generic type like
     * {@code IllegalStateException}, a name every class of a library starts with: its mentions are not listed.
     */
    int MAX_MENTION_CHUNKS = 100;

    /**
     * The chunks of the files a query names, best first, and after them the chunks that mention one of its
     * identifiers - together at most {@code limit}:
     * <ol>
     *     <li>files whose path ends with one of the paths,</li>
     *     <li>files named after one of the identifiers, segments or file-stem words, or with one of the file
     *     names,</li>
     *     <li>files whose name starts with one of the identifiers ({@code ...Test}, {@code ...Config}) and that
     *     contain it,</li>
     *     <li>any chunk that contains one of the identifiers as a whole - its canonical form as a term
     *     ({@code SPRING_PROFILES_ACTIVE} in a README) -, best text rank first; only for the identifiers that at most
     *     {@value #MAX_MENTION_CHUNKS} chunks within the filters contain.</li>
     * </ol>
     * Of a file named after an identifier, segment or file-stem word, the chunks that contain it and the first chunk
     * are returned; of a file whose name starts with an identifier, the chunks that contain that identifier.
     */
    ExactMatches exactIdentifiers(NamedFiles named, SearchFilters filters, int limit);

    /**
     * How many chunks of the active revisions of all repositories contain each of the terms, as of the last refresh
     * ({@code IndexRepository#refreshTermFrequencies}). Terms in only a few chunks may be missing: they count as rare.
     *
     * @return the frequencies, or {@link TermFrequencies#UNKNOWN} if they were never computed
     */
    TermFrequencies termFrequencies(Set<String> terms);

    /**
     * For each of the words that at most {@code maxWordChunks} chunks of the active revisions contain - none, or only a
     * few -, how many do, and the stored terms ({@link #termFrequencies}) most similar to it by trigrams, as candidates
     * for what was meant: most similar first, at most {@code perWord} each. A word that more chunks contain gets
     * nothing. Words are lower-case runs of letters.
     *
     * @return the candidates, or {@link SimilarTerms#UNAVAILABLE} if the database cannot compare terms by trigrams
     * (no {@code pg_trgm}, or its index on the terms does not exist yet)
     */
    SimilarTerms similarTerms(Set<String> words, int maxWordChunks, int perWord);

    /**
     * What a query names, as {@code IdentifierTerms} extracts it.
     *
     * @param identifiers   canonical forms of identifiers - lower-case letters and digits - matched against the
     *                      canonical form of a file's name without extension ({@code keyreferencecryptoservice}),
     *                      for equality and as its start, and against the terms of every chunk
     * @param fileStemWords words of the query without boundaries - lower-case letters and digits - matched against
     *                      the canonical form of a file's name without extension, for equality only
     * @param fileNames     file names in lower case ({@code application.yml}), matched against a file's name
     * @param pathSuffixes  paths in lower case ({@code src/main/resources/application.yml}), matched against the end
     *                      of a file's path at a directory boundary
     * @param segments      canonical forms of the segments of dotted names ({@code failoverretry}), matched against
     *                      the canonical form of a file's name for equality only
     */
    record NamedFiles(Set<String> identifiers, Set<String> fileStemWords, Set<String> fileNames,
                      Set<String> pathSuffixes, Set<String> segments) {

        public NamedFiles {
            identifiers = Set.copyOf(identifiers);
            fileStemWords = Set.copyOf(fileStemWords);
            fileNames = Set.copyOf(fileNames);
            pathSuffixes = Set.copyOf(pathSuffixes);
            segments = Set.copyOf(segments);
        }

        public NamedFiles(Set<String> identifiers, Set<String> fileStemWords, Set<String> fileNames,
                          Set<String> pathSuffixes) {
            this(identifiers, fileStemWords, fileNames, pathSuffixes, Set.of());
        }

        public boolean isEmpty() {
            return identifiers.isEmpty() && fileStemWords.isEmpty() && fileNames.isEmpty() && pathSuffixes.isEmpty()
                    && segments.isEmpty();
        }
    }

    /**
     * The exact matches of a query, in the order of {@link #exactIdentifiers}: the chunks of the files it names
     * (tiers 1 to 3), then the chunks that only mention one of its identifiers (tier 4). They are kept apart because
     * a mention is a weaker signal than a file named after the identifier - the documentation explaining a class
     * mentions it, too.
     */
    record ExactMatches(List<SearchHit> named, List<SearchHit> mentioning) {

        public static final ExactMatches NONE = new ExactMatches(List.of(), List.of());

        public ExactMatches {
            named = List.copyOf(named);
            mentioning = List.copyOf(mentioning);
        }

        /** All matches, the named files first. */
        public List<SearchHit> all() {
            List<SearchHit> all = new ArrayList<>(named);
            all.addAll(mentioning);
            return List.copyOf(all);
        }
    }

    /**
     * Document frequencies of terms over the chunks of the active revisions.
     *
     * @param chunks      the number of chunks they were counted over; 0 if they were never computed
     * @param frequencies the number of chunks containing each term, for the terms asked for that are known
     */
    record TermFrequencies(int chunks, Map<String, Integer> frequencies) {

        public static final TermFrequencies UNKNOWN = new TermFrequencies(0, Map.of());

        public TermFrequencies {
            frequencies = Map.copyOf(frequencies);
        }

        public boolean known() {
            return chunks > 0;
        }

        /** The number of chunks containing the term; 0 for a term missing from the statistics. */
        public int of(String term) {
            return frequencies.getOrDefault(term, 0);
        }
    }

    /**
     * Stored terms similar to the words of a query that no chunk or only a few contain.
     *
     * @param available  whether the database could compare terms by trigrams at all
     * @param candidates for each word that has any, its candidates, most similar first
     * @param wordChunks for each word that has candidates, the number of chunks containing the word itself
     */
    record SimilarTerms(boolean available, Map<String, List<SimilarTerm>> candidates, Map<String, Integer> wordChunks) {

        public static final SimilarTerms UNAVAILABLE = new SimilarTerms(false, Map.of(), Map.of());

        public SimilarTerms {
            candidates = candidates.entrySet().stream()
                    .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> List.copyOf(entry.getValue())));
            wordChunks = Map.copyOf(wordChunks);
        }

        /** Candidates for words that no chunk contains. */
        public SimilarTerms(boolean available, Map<String, List<SimilarTerm>> candidates) {
            this(available, candidates, Map.of());
        }

        /** The candidates for a word, none if it has none. */
        public List<SimilarTerm> of(String word) {
            return candidates.getOrDefault(word, List.of());
        }

        /** The number of chunks containing a word; 0 if none does, or if it has no candidates. */
        public int chunksOf(String word) {
            return wordChunks.getOrDefault(word, 0);
        }
    }

    /**
     * A stored term similar to a word.
     *
     * @param term       the term
     * @param chunks     the number of chunks containing it
     * @param similarity its trigram similarity to the word, 0 to 1
     */
    record SimilarTerm(String term, int chunks, double similarity) {
    }
}
