package ch.admin.bit.jeap.context.domain.search;

import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.mockito.Mockito.after;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

class TermStatisticsTest {

    private static final long WAIT = Duration.ofSeconds(5).toMillis();

    private final IndexRepository index = mock(IndexRepository.class);
    private final TermStatistics statistics = new TermStatistics(index, Duration.ofMillis(50));

    @AfterEach
    void close() {
        statistics.destroy();
    }

    @Test
    void aPublish_isCountedAfterTheDelay() {
        statistics.refreshSoon();

        verify(index, timeout(WAIT)).refreshTermFrequencies();
        verify(index, timeout(WAIT)).indexTermsForSimilarity();
    }

    @Test
    void severalPublishesWithinTheDelayScheduleOneRefresh() {
        statistics.refreshSoon();
        statistics.refreshSoon();

        verify(index, timeout(WAIT)).refreshTermFrequencies();
        verify(index, after(300).times(1)).refreshTermFrequencies();
    }
}
