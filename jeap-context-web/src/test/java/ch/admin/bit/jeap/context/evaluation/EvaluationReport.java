package ch.admin.bit.jeap.context.evaluation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;

/**
 * What the evaluation found: per model its size, load time and indexing throughput, and per direction - the
 * language of the question to the language of the content - how often the expected document came first and among the
 * first five, and the mean reciprocal rank within the first {@value EmbeddingEvaluationIT#DEPTH} documents. Written
 * as {@code report.md}, and every ranking as {@code rankings.csv} for comparing runs.
 */
record EvaluationReport(EvaluationSet set, List<ModelResult> results, int threads) {

    /** The directions, in the order of the report: question language, content language. */
    private static final List<List<String>> DIRECTIONS = List.of(
            List.of("en", "en"), List.of("de", "en"), List.of("en", "de"), List.of("de", "de"));

    /**
     * Where one question in one language ranked its expected document.
     *
     * @param hybridRank    in the service's search, 0 if not within the depth
     * @param semanticRank  in the semantic search alone, 0 if not within the depth
     * @param hybridFirst   the first document the service's search found
     * @param semanticFirst the first document the semantic search alone found
     */
    record Ranking(String question, String questionLanguage, String contentLanguage, int hybridRank,
                   int semanticRank, String hybridFirst, String semanticFirst) {
    }

    record ModelResult(CandidateModel candidate, long modelBytes, Duration load,
                       SwitchableEmbeddingModel.Throughput throughput, Map<String, Integer> chunks,
                       List<Ranking> rankings) {
    }

    /** Writes the report and the rankings into the directory, and returns the report. */
    String write(Path directory) {
        String markdown = markdown();
        try {
            Files.createDirectories(directory);
            Files.writeString(directory.resolve("report.md"), markdown);
            Files.writeString(directory.resolve("rankings.csv"), csv());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return markdown;
    }

    private String markdown() {
        StringBuilder out = new StringBuilder("# Embedding evaluation\n\n");
        Map<String, Integer> chunks = results.isEmpty() ? Map.of() : results.getFirst().chunks();
        out.append(format("The same %d questions, each asked in English and in German, about %s. "
                        + "ONNX Runtime with %d threads. ",
                set.corpora().stream().mapToInt(corpus -> corpus.questions().size()).sum(),
                set.corpora().stream().map(corpus -> "`%s` (%s, %d questions, %s chunks)".formatted(
                        corpus.repository(), language(corpus.language()), corpus.questions().size(),
                        chunks.getOrDefault(corpus.repository(), 0))).collect(Collectors.joining(" and ")),
                threads));
        out.append("""
                Each cell: the share of questions whose expected document came first / is among the first five \
                documents / the mean reciprocal rank within the first %d documents.

                """.formatted(EmbeddingEvaluationIT.DEPTH));

        out.append("## Models\n\n| Model | Size | Load | Indexing throughput |\n|---|---:|---:|---:|\n");
        for (ModelResult result : results) {
            out.append(format("| %s | %.0f MB | %.1f s | %.1f chunks/s (%d chunks in %.1f s) |\n",
                    result.candidate().id(), result.modelBytes() / 1e6, result.load().toMillis() / 1000.0,
                    result.throughput().perSecond(), result.throughput().texts(),
                    result.throughput().nanos() / 1e9));
        }
        table(out, "Search as the tools use it (semantic, keyword and exact matches fused)", Ranking::hybridRank);
        table(out, "Semantic search alone", Ranking::semanticRank);

        out.append("\n## Rank per question\n\nRank of the expected document in the search as the tools use it / in "
                + "the semantic search alone; - not among the first %d.\n\n| Question | Asked in |"
                .formatted(EmbeddingEvaluationIT.DEPTH));
        results.forEach(result -> out.append(" ").append(result.candidate().id()).append(" |"));
        out.append("\n|---|---|").append("---|".repeat(results.size())).append('\n');
        if (!results.isEmpty()) {
            List<Ranking> first = results.getFirst().rankings();
            for (int i = 0; i < first.size(); i++) {
                Ranking ranking = first.get(i);
                out.append("| %s | %s → %s |".formatted(ranking.question(), ranking.questionLanguage(),
                        ranking.contentLanguage()));
                for (ModelResult result : results) {
                    Ranking of = result.rankings().get(i);
                    out.append(" %s / %s |".formatted(rank(of.hybridRank()), rank(of.semanticRank())));
                }
                out.append('\n');
            }
        }
        return out.toString();
    }

    private void table(StringBuilder out, String title, ToIntFunction<Ranking> rank) {
        out.append("\n## ").append(title).append("\n\n| Model |");
        DIRECTIONS.forEach(direction -> out.append(" %s → %s |".formatted(direction.get(0).toUpperCase(Locale.ROOT),
                direction.get(1).toUpperCase(Locale.ROOT))));
        out.append(" All |\n|---|").append("---:|".repeat(DIRECTIONS.size() + 1)).append('\n');
        for (ModelResult result : results) {
            out.append("| ").append(result.candidate().id()).append(" |");
            for (List<String> direction : DIRECTIONS) {
                out.append(' ').append(Metrics.of(result.rankings().stream()
                        .filter(ranking -> ranking.questionLanguage().equals(direction.get(0))
                                && ranking.contentLanguage().equals(direction.get(1)))
                        .mapToInt(rank).toArray())).append(" |");
            }
            out.append(' ').append(Metrics.of(result.rankings().stream().mapToInt(rank).toArray())).append(" |\n");
        }
    }

    private String csv() {
        StringBuilder out = new StringBuilder(
                "model,question,question_language,content_language,hybrid_rank,semantic_rank,hybrid_first,"
                        + "semantic_first\n");
        for (ModelResult result : results) {
            for (Ranking ranking : result.rankings()) {
                out.append(String.join(",", result.candidate().id(), ranking.question(), ranking.questionLanguage(),
                        ranking.contentLanguage(), String.valueOf(ranking.hybridRank()),
                        String.valueOf(ranking.semanticRank()),
                        ranking.hybridFirst() == null ? "" : ranking.hybridFirst(),
                        ranking.semanticFirst() == null ? "" : ranking.semanticFirst())).append('\n');
            }
        }
        return out.toString();
    }

    /** Numbers as in the documentation, with a decimal point whatever the locale of the machine. */
    private static String format(String format, Object... arguments) {
        return String.format(Locale.ROOT, format, arguments);
    }

    private static String rank(int rank) {
        return rank == 0 ? "-" : String.valueOf(rank);
    }

    private static String language(String code) {
        return Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH);
    }

    /** Hit rates and mean reciprocal rank of a set of ranks, 0 meaning not found. */
    record Metrics(double first, double firstFive, double reciprocalRank, int questions) {

        static Metrics of(int[] ranks) {
            int first = 0;
            int firstFive = 0;
            double reciprocal = 0;
            for (int rank : ranks) {
                first += rank == 1 ? 1 : 0;
                firstFive += rank >= 1 && rank <= 5 ? 1 : 0;
                reciprocal += rank == 0 ? 0 : 1.0 / rank;
            }
            int n = Math.max(1, ranks.length);
            return new Metrics((double) first / n, (double) firstFive / n, reciprocal / n, ranks.length);
        }

        @Override
        public String toString() {
            return format("%.2f / %.2f / %.2f", first, firstFive, reciprocalRank);
        }
    }
}
