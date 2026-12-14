package ch.admin.bit.jeap.context.domain.indexing;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.time.Duration;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class IndexingScheduleTest {

    private final IndexingJobs jobs = mock(IndexingJobs.class);

    @Test
    void scheduled_submitsAllRepositories_withoutForcing_asTheSchedule() throws Exception {
        IndexingSchedule schedule = new IndexingSchedule(properties("* * * * * *", "America/New_York"), jobs);
        schedule.afterPropertiesSet();
        try {
            verify(jobs, timeout(Duration.ofSeconds(3).toMillis())).submitAll(org.mockito.ArgumentMatchers.eq(false), org.mockito.ArgumentMatchers.eq(IndexingJobs.Trigger.SCHEDULE), org.mockito.ArgumentMatchers.any(java.time.Instant.class));
        } finally {
            schedule.destroy();
        }
    }

    @Test
    void withoutSchedule_nothingIsSubmitted() throws Exception {
        IndexingSchedule schedule = new IndexingSchedule(properties("-", "Europe/Zurich"), jobs);
        schedule.afterPropertiesSet();
        Thread.sleep(1200);
        schedule.destroy();

        verifyNoInteractions(jobs);
    }

    private static IndexingProperties properties(String schedule, String zone) {
        return new Binder(new MapConfigurationPropertySource(Map.of(
                "jeap.context.indexing.schedule", schedule,
                "jeap.context.indexing.schedule-zone", zone,
                "jeap.context.repositories[0].id", "orders",
                "jeap.context.repositories[0].uri", "https://example.org/orders.git",
                "jeap.context.repositories[1].id", "handbook",
                "jeap.context.repositories[1].uri", "https://example.org/handbook.git")))
                .bindOrCreate("jeap.context", IndexingProperties.class);
    }
}
