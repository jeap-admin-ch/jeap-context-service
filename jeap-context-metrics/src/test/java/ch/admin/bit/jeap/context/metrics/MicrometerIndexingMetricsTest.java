package ch.admin.bit.jeap.context.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MicrometerIndexingMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MicrometerIndexingMetrics metrics = new MicrometerIndexingMetrics(registry);

    @Test
    void runsAreTimedPerRepositoryAndOutcome() {
        metrics.runCompleted("orders", "default", "INDEXED", Duration.ofSeconds(3));
        metrics.runCompleted("orders", "default", "INDEXED", Duration.ofSeconds(5));
        metrics.runCompleted("orders", "default", "FAILED", Duration.ofSeconds(1));

        assertThat(registry.get("jeap.context.runs").tags("repository", "orders", "outcome", "INDEXED").timer()
                .count()).isEqualTo(2);
        assertThat(registry.get("jeap.context.runs").tags("outcome", "FAILED").timer().count()).isEqualTo(1);
    }

    @Test
    void phasesOfARunAreTimedPerRepositoryAndPhase() {
        Map<String, Duration> phases = new java.util.LinkedHashMap<>();
        phases.put("clone", Duration.ofMillis(900));
        phases.put("copy", Duration.ofSeconds(37));
        metrics.runPhases("orders", "default", phases);
        metrics.runPhases("orders", "default", Map.of("clone", Duration.ofMillis(100)));

        assertThat(registry.get("jeap.context.runs.phase").tags("repository", "orders", "phase", "clone").timer()
                .totalTime(java.util.concurrent.TimeUnit.MILLISECONDS)).isEqualTo(1000);
        assertThat(registry.get("jeap.context.runs.phase").tags("phase", "clone").timer().count()).isEqualTo(2);
        assertThat(registry.get("jeap.context.runs.phase").tags("phase", "copy").timer().count()).isEqualTo(1);
        assertThat(registry.find("jeap.context.runs.phase").tags("phase", "embed").timers())
                .as("a phase the run did not reach").isEmpty();
        assertThat(registry.find("jeap.context.runs").timers()).as("not the run itself").isEmpty();
    }

    @Test
    void runsOverAllRepositoriesAreTimedPerTrigger() {
        metrics.allRunsCompleted("schedule", Duration.ofMinutes(42));
        metrics.allRunsCompleted("api", Duration.ofMinutes(3));
        metrics.allRunsCompleted("api", Duration.ofMinutes(5));

        assertThat(registry.get("jeap.context.runs.all").tags("trigger", "schedule").timer()
                .totalTime(java.util.concurrent.TimeUnit.MINUTES)).isEqualTo(42);
        assertThat(registry.get("jeap.context.runs.all").tags("trigger", "api").timer().count()).isEqualTo(2);
        assertThat(registry.find("jeap.context.runs").timers()).as("not a run of one repository").isEmpty();
    }

    @Test
    void filesAreCountedPerResult() {
        metrics.filesIndexed("orders", "default", 9, 4, 1, Map.of("binary", 2, "oversize", 1));

        assertThat(registry.get("jeap.context.files").tags("result", "indexed").counter().count()).isEqualTo(9);
        assertThat(registry.get("jeap.context.files").tags("result", "reused").counter().count()).isEqualTo(4);
        assertThat(registry.get("jeap.context.files").tags("result", "parser_fallback").counter().count())
                .isEqualTo(1);
        assertThat(registry.get("jeap.context.files").tags("result", "binary").counter().count()).isEqualTo(2);
        assertThat(registry.get("jeap.context.files").tags("result", "oversize").counter().count()).isEqualTo(1);
    }

    @Test
    void embeddingThroughput_andSearchPhases() {
        metrics.chunksEmbedded("orders", "default", 32, Duration.ofMillis(800));
        metrics.searchCompleted(Duration.ofMillis(10), Duration.ofMillis(20), Duration.ofMillis(5), null, 7);

        assertThat(registry.get("jeap.context.embedding.chunks").counter().count()).isEqualTo(32);
        assertThat(registry.get("jeap.context.embedding").timer().totalTime(java.util.concurrent.TimeUnit.MILLISECONDS))
                .isEqualTo(800);
        assertThat(registry.get("jeap.context.search").tags("phase", "semantic").timer().count()).isEqualTo(1);
        assertThat(registry.get("jeap.context.search.results").summary().totalAmount()).isEqualTo(7);
        // no test code was left out of that search: nothing to count
        assertThat(registry.find("jeap.context.search").tags("phase", "tests_hint").timer()).isNull();

        metrics.searchCompleted(Duration.ofMillis(10), Duration.ofMillis(20), Duration.ofMillis(5),
                Duration.ofMillis(3), 7);
        assertThat(registry.get("jeap.context.search").tags("phase", "tests_hint").timer().count()).isEqualTo(1);
    }

    @Test
    void discoveriesAreTimedPerSourceAndOutcome_andTheirRepositoriesGauged() {
        metrics.discoveryCompleted("github:Example-Services", "SUCCEEDED", Duration.ofMillis(800));
        metrics.discoveryCompleted("github:Example-Services", "FAILED", Duration.ofMillis(30));
        metrics.discoveredRepositories("github:Example-Services", 41);
        metrics.discoveredRepositories("github:Example-Services", 40);

        assertThat(registry.get("jeap.context.discovery").tags("source", "github:Example-Services", "outcome", "SUCCEEDED")
                .timer().count()).isEqualTo(1);
        assertThat(registry.get("jeap.context.discovery").tags("outcome", "FAILED").timer().count()).isEqualTo(1);
        assertThat(registry.get("jeap.context.discovery.repositories").tags("source", "github:Example-Services").gauge()
                .value()).isEqualTo(40);
    }

    @Test
    void removedRepositoriesAreCounted() {
        metrics.repositoryRemoved();
        metrics.repositoryRemoved();

        assertThat(registry.get("jeap.context.repositories.removed").counter().count()).isEqualTo(2);
    }
}
