package ch.admin.bit.jeap.context.domain.indexing;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.catalog.KnownRepository;
import ch.admin.bit.jeap.context.domain.catalog.RepositoryCatalog;
import ch.admin.bit.jeap.context.domain.port.IndexingMetrics;
import ch.admin.bit.jeap.context.domain.port.IndexingQueue;
import ch.admin.bit.jeap.context.domain.search.TermStatistics;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class IndexingJobsTest {
    @Test
    void submitsKnownRepositoriesToTheSharedQueue() throws Exception {
        IndexingProperties properties = mock(IndexingProperties.class, Answers.RETURNS_DEEP_STUBS);
        when(properties.indexing().concurrency()).thenReturn(1);
        var repository = new IndexingProperties.Repository("orders", "https://example.org/orders", null,
                null, null, null, "applications");
        var catalog = mock(RepositoryCatalog.class);
        when(catalog.repository("orders")).thenReturn(Optional.of(new KnownRepository(repository, "configured")));
        var queue = mock(IndexingQueue.class);
        when(queue.submit(List.of(repository), true, null, null))
                .thenReturn(Map.of("orders", IndexingJobs.Submission.ALREADY_QUEUED));
        try (var jobs = new IndexingJobs(properties, catalog, mock(IndexingService.class), queue,
                mock(IndexingMetrics.class), mock(TermStatistics.class))) {
            assertThat(jobs.submit("unknown", true)).isEqualTo(IndexingJobs.Submission.UNKNOWN_REPOSITORY);
            assertThat(jobs.submit("orders", true)).isEqualTo(IndexingJobs.Submission.ALREADY_QUEUED);
            verify(queue).submit(List.of(repository), true, null, null);
            verifyNoMoreInteractions(queue);
        }
    }
}
