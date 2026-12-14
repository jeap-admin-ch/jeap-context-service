package ch.admin.bit.jeap.context.domain.search;

import ch.admin.bit.jeap.context.domain.port.SearchHit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Reciprocal rank fusion of the semantic, the lexical and the exact-identifier result lists:
 * {@code score(d) = sum 1 / (k + rank(d))} over the lists that contain {@code d}, ranks from 1. The paths' scores are
 * not comparable, their ranks are. Chunks are identified by their id, so a chunk found by several paths appears once,
 * with the original semantic and lexical scores.
 * <p>
 * The third list holds the files the query names - after an identifier in any spelling, by file name or by path -,
 * and it counts {@link #EXACT_WEIGHT} times: a query naming {@code KeyReferenceCryptoService} asks for that class.
 * Without it, the documentation explaining the class is found by both other paths and outranks the class itself.
 * <p>
 * The chunks that only mention one of the query's identifiers ({@code SPRING_PROFILES_ACTIVE} in a README) follow the
 * named files in that list, their ranks continuing after them. When the query is a name or a few keywords and names no
 * file that exists, they are the best exact evidence there is and count {@link #EXACT_WEIGHT} times. Beside a named
 * file, or in a sentence, they count only {@link #MENTION_WEIGHT} times: with the ranks of one list so close
 * ({@link #K}), the documents mentioning a class would otherwise get nearly the same boost as the class itself and
 * outrank it again through the other two paths, and an identifier incidental to a question would decide its answer.
 * <p>
 * When the query names a repository, the semantic and lexical searches restricted to it are two more lists, counted
 * like the others: the repository's chunks rise, those of other repositories stay.
 * <p>
 * Of the fused list, the first {@code limit} results hold at most {@value #MAX_CHUNKS_PER_FILE} chunks of one file and
 * one chunk of each content - the same README in two repositories is listed once. The chunks this leaves out move
 * down, behind the others, and fill the results only if there are not enough others.
 */
public final class ReciprocalRankFusion {

    public static final int K = 60;
    public static final double EXACT_WEIGHT = 2.0;
    public static final double MENTION_WEIGHT = 0.5;
    /** Upper bound of the chunks of one file among the results, while there are other results. */
    public static final int MAX_CHUNKS_PER_FILE = 2;

    private ReciprocalRankFusion() {
    }

    public static List<SearchHit> fuse(List<SearchHit> semantic, List<SearchHit> lexical, int limit) {
        return fuse(semantic, lexical, List.of(), limit);
    }

    public static List<SearchHit> fuse(List<SearchHit> semantic, List<SearchHit> lexical, List<SearchHit> exact,
                                       int limit) {
        return fuse(semantic, lexical, exact, List.of(), limit);
    }

    /**
     * @param exact      the chunks of the files the query names, best first
     * @param mentioning the chunks that mention one of the query's identifiers, best first, ranked after
     *                   {@code exact}; weighted like it if it is empty, else {@link #MENTION_WEIGHT}
     */
    public static List<SearchHit> fuse(List<SearchHit> semantic, List<SearchHit> lexical, List<SearchHit> exact,
                                       List<SearchHit> mentioning, int limit) {
        return fuse(new Lists(semantic, lexical, exact, mentioning, mentionWeight(!exact.isEmpty(), false),
                List.of(), List.of()), limit);
    }

    /**
     * The weight of the chunks mentioning an identifier: {@link #EXACT_WEIGHT} for a query that is a name or a few
     * keywords and names no file that exists, else {@link #MENTION_WEIGHT}.
     */
    public static double mentionWeight(boolean namedFiles, boolean sentence) {
        return namedFiles || sentence ? MENTION_WEIGHT : EXACT_WEIGHT;
    }

    public static List<SearchHit> fuse(Lists lists, int limit) {
        Map<UUID, Fused> fused = new LinkedHashMap<>();
        add(fused, lists.semantic(), 1.0, 0, Source.SEMANTIC);
        add(fused, lists.lexical(), 1.0, 0, Source.LEXICAL);
        add(fused, lists.exact(), EXACT_WEIGHT, 0, Source.EXACT);
        add(fused, lists.mentioning(), lists.mentionWeight(), lists.exact().size(), Source.EXACT);
        add(fused, lists.repositorySemantic(), 1.0, 0, Source.SEMANTIC);
        add(fused, lists.repositoryLexical(), 1.0, 0, Source.LEXICAL);
        List<Fused> ranked = new ArrayList<>(fused.values());
        // deterministic: equal scores are ordered by path and position
        ranked.sort(Comparator.comparingDouble((Fused f) -> -f.score)
                .thenComparing(f -> f.hit.repositoryId())
                .thenComparing(f -> f.hit.path())
                .thenComparingInt(f -> f.hit.startLine()));
        return diverse(ranked.stream().map(f -> f.hit.withScores(f.score, f.vector, f.keyword)).toList(), limit);
    }

    private static void add(Map<UUID, Fused> fused, List<SearchHit> list, double weight, int rankOffset,
                            Source source) {
        for (int i = 0; i < list.size(); i++) {
            SearchHit hit = list.get(i);
            Fused entry = fused.computeIfAbsent(hit.chunkId(), id -> new Fused(hit));
            entry.score += weight / (K + rankOffset + i + 1);
            // a restricted search scores a chunk as the unrestricted one does
            if (source == Source.SEMANTIC && entry.vector == null) {
                entry.vector = hit.score();
            } else if (source == Source.LEXICAL && entry.keyword == null) {
                entry.keyword = hit.score();
            }
        }
    }

    /**
     * The first {@code limit} of the ranked hits with at most {@link #MAX_CHUNKS_PER_FILE} chunks per file and no
     * content twice; what that leaves out follows, in its order, if there are not enough others.
     */
    static List<SearchHit> diverse(List<SearchHit> ranked, int limit) {
        List<SearchHit> results = new ArrayList<>();
        List<SearchHit> deferred = new ArrayList<>();
        Map<String, Integer> perFile = new HashMap<>();
        Set<String> contents = new HashSet<>();
        for (SearchHit hit : ranked) {
            if (results.size() == limit) {
                break;
            }
            String file = hit.repositoryId() + "\n" + hit.path();
            if (perFile.getOrDefault(file, 0) >= MAX_CHUNKS_PER_FILE || !contents.add(hit.content())) {
                deferred.add(hit);
            } else {
                perFile.merge(file, 1, Integer::sum);
                results.add(hit);
            }
        }
        for (SearchHit hit : deferred) {
            if (results.size() == limit) {
                break;
            }
            results.add(hit);
        }
        return List.copyOf(results);
    }

    /**
     * The ranked lists of one search.
     *
     * @param semantic           the semantic search, most similar first
     * @param lexical            the keyword search, best text rank first
     * @param exact              the chunks of the files the query names, best first
     * @param mentioning         the chunks that mention one of the query's identifiers, ranked after {@code exact}
     * @param mentionWeight      the weight of {@code mentioning} ({@link #mentionWeight(boolean, boolean)})
     * @param repositorySemantic the semantic search restricted to the repositories the query names, or none
     * @param repositoryLexical  the keyword search restricted to the repositories the query names, or none
     */
    public record Lists(List<SearchHit> semantic, List<SearchHit> lexical, List<SearchHit> exact,
                        List<SearchHit> mentioning, double mentionWeight, List<SearchHit> repositorySemantic,
                        List<SearchHit> repositoryLexical) {
    }

    private enum Source {
        SEMANTIC, LEXICAL, EXACT
    }

    private static final class Fused {
        private final SearchHit hit;
        private double score;
        private Double vector;
        private Double keyword;

        private Fused(SearchHit hit) {
            this.hit = hit;
        }
    }
}
