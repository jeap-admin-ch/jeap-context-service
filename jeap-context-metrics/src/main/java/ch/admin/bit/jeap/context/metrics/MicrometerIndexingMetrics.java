package ch.admin.bit.jeap.context.metrics;

import ch.admin.bit.jeap.context.domain.port.IndexingMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The meters of indexing and search.
 *
 * <ul>
 *     <li>{@code jeap.context.runs} (timer; {@code repository}, {@code outcome}) - every indexing run of one
 *     repository and how long it took, from the clone to the publication. Alarm on {@code outcome=FAILED} or
 *     {@code LIMIT_EXCEEDED}.</li>
 *     <li>{@code jeap.context.runs.phase} (timer; {@code repository}, {@code phase}: {@code clone}, {@code read},
 *     {@code embed}, {@code write}, {@code copy}, {@code terms}, {@code publish}) - where the time of a run went, for
 *     each phase it reached.</li>
 *     <li>{@code jeap.context.runs.all} (timer; {@code trigger}: {@code schedule}, {@code api}) - a run over all
 *     configured repositories, from the start of the first repository to the end of the last.</li>
 *     <li>{@code jeap.context.files} (counter; {@code repository}, {@code result}) - files of published runs:
 *     {@code indexed}, {@code reused} (of the indexed, taken over unchanged), {@code parser_fallback} (of the indexed,
 *     chunked generically because their parser failed) or the reason they were skipped.</li>
 *     <li>{@code jeap.context.embedding} (timer; {@code repository}) - one call of the embedding model, and
 *     {@code jeap.context.embedding.chunks} (counter) the chunks embedded: together the embedding throughput.</li>
 *     <li>{@code jeap.context.search} (timer; {@code phase}: {@code embedding}, {@code semantic}, {@code lexical},
 *     {@code tests_hint}) - where the time of a search goes, and {@code jeap.context.search.results} the results
 *     returned.</li>
 *     <li>{@code jeap.context.discovery} (timer; {@code source}, {@code outcome}: {@code SUCCEEDED}, {@code FAILED}) -
 *     every listing of a source. Alarm on {@code outcome=FAILED}: the source's last listing stays in use.</li>
 *     <li>{@code jeap.context.discovery.repositories} (gauge; {@code source}) - the repositories of a source the
 *     catalog holds after its last discovery.</li>
 *     <li>{@code jeap.context.repositories.removed} (counter) - repositories removed from the index because they were
 *     neither configured nor discovered for longer than the grace period.</li>
 * </ul>
 */
public class MicrometerIndexingMetrics implements IndexingMetrics {

    private final MeterRegistry registry;
    private final DistributionSummary searchResults;
    private final Counter repositoriesRemoved;
    private final Map<String, AtomicInteger> discoveredRepositories = new ConcurrentHashMap<>();

    public MicrometerIndexingMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.searchResults = DistributionSummary.builder("jeap.context.search.results")
                .description("Results returned by a search")
                .register(registry);
        this.repositoriesRemoved = Counter.builder("jeap.context.repositories.removed")
                .description("Repositories removed from the index because they were no longer known")
                .register(registry);
    }

    @Override
    public void runCompleted(String repositoryId, String corpus, String outcome, Duration duration) {
        Timer.builder("jeap.context.runs")
                .description("Indexing runs per repository and outcome")
                .tag("repository", repositoryId)
                .tag("corpus", corpus)
                .tag("outcome", outcome)
                .register(registry)
                .record(duration);
    }

    @Override
    public void runPhases(String repositoryId, String corpus, Map<String, Duration> phases) {
        phases.forEach((phase, duration) -> Timer.builder("jeap.context.runs.phase")
                .description("Time spent per phase of an indexing run")
                .tag("repository", repositoryId)
                .tag("corpus", corpus)
                .tag("phase", phase)
                .register(registry)
                .record(duration));
    }

    @Override
    public void allRunsCompleted(String trigger, Duration duration) {
        Timer.builder("jeap.context.runs.all")
                .description("Indexing runs over all configured repositories, per trigger")
                .tag("trigger", trigger)
                .register(registry)
                .record(duration);
    }

    @Override
    public void filesIndexed(String repositoryId, String corpus, int indexed, int reused, int parserFallbacks,
                             Map<String, Integer> skipped) {
        files(repositoryId, corpus, "indexed").increment(indexed);
        files(repositoryId, corpus, "reused").increment(reused);
        files(repositoryId, corpus, "parser_fallback").increment(parserFallbacks);
        skipped.forEach((reason, count) -> files(repositoryId, corpus, reason).increment(count));
    }

    @Override
    public void chunksEmbedded(String repositoryId, String corpus, int chunks, Duration duration) {
        Timer.builder("jeap.context.embedding")
                .description("Calls of the embedding model while indexing")
                .tag("repository", repositoryId)
                .tag("corpus", corpus)
                .register(registry)
                .record(duration);
        Counter.builder("jeap.context.embedding.chunks")
                .description("Chunks embedded while indexing")
                .tag("repository", repositoryId)
                .tag("corpus", corpus)
                .register(registry)
                .increment(chunks);
    }

    @Override
    public void searchCompleted(Duration embedding, Duration semantic, Duration lexical, Duration testsHint,
                                int results) {
        searchPhase("embedding").record(embedding);
        searchPhase("semantic").record(semantic);
        searchPhase("lexical").record(lexical);
        if (testsHint != null) {
            searchPhase("tests_hint").record(testsHint);
        }
        searchResults.record(results);
    }

    @Override
    public void discoveryCompleted(String source, String outcome, Duration duration) {
        Timer.builder("jeap.context.discovery")
                .description("Discoveries of the repositories of a source, per outcome")
                .tag("source", source)
                .tag("outcome", outcome)
                .register(registry)
                .record(duration);
    }

    @Override
    public void discoveredRepositories(String source, int repositories) {
        discoveredRepositories.computeIfAbsent(source, key -> {
            AtomicInteger value = new AtomicInteger();
            Gauge.builder("jeap.context.discovery.repositories", value, AtomicInteger::get)
                    .description("Repositories of a source the catalog holds")
                    .tag("source", key)
                    .register(registry);
            return value;
        }).set(repositories);
    }

    @Override
    public void repositoryRemoved() {
        repositoriesRemoved.increment();
    }

    private Counter files(String repositoryId, String corpus, String result) {
        return Counter.builder("jeap.context.files")
                .description("Files of published indexing runs, indexed or skipped by reason")
                .tag("repository", repositoryId)
                .tag("corpus", corpus)
                .tag("result", result)
                .register(registry);
    }

    private Timer searchPhase(String phase) {
        return Timer.builder("jeap.context.search")
                .description("Time spent per phase of a search")
                .tag("phase", phase)
                .register(registry);
    }
}
