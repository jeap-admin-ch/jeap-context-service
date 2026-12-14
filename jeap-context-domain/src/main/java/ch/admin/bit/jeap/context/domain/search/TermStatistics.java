package ch.admin.bit.jeap.context.domain.search;

import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps the term frequencies the keyword search chooses its terms by ({@link LexicalTerms}) up to date: they are
 * counted over all active chunks once a revision has been published, in the background and {@link #DELAY} after the
 * publish, collecting the publishes in between. For a database batch the final worker schedules one refresh
 * after its last acknowledgement. Searches can use the previous counts during the refresh.
 * <p>
 * The stored terms are also the vocabulary that typo tolerance compares unknown query words with
 * ({@link TypoCorrection}). Its trigram index is created at startup and after every count if it is missing - when
 * {@code pg_trgm} was installed after the schema migration, too. Without {@code pg_trgm} search works without typo
 * tolerance, which is logged once at startup.
 */
public class TermStatistics implements ApplicationListener<ApplicationReadyEvent>, DisposableBean {

    /** How long after a publish the frequencies are counted, collecting the publishes in between. */
    public static final Duration DELAY = Duration.ofSeconds(30);

    private static final Logger log = LoggerFactory.getLogger(TermStatistics.class);

    private final IndexRepository index;
    private final Duration delay;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("term-statistics").daemon().factory());
    private final AtomicBoolean scheduled = new AtomicBoolean();

    public TermStatistics(IndexRepository index, Duration delay) {
        this.index = index;
        this.delay = delay;
    }

    /** Coalesce requests received within the delay into one background refresh. */
    public void refreshSoon() {
        if (scheduled.compareAndSet(false, true)) {
            executor.schedule(() -> {
                scheduled.set(false);
                refreshLogged();
            }, delay.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    /** Counts the frequencies now, in the caller's thread. */
    public void refresh() {
        long started = System.nanoTime();
        index.refreshTermFrequencies();
        log.info("Counted the term frequencies of the active chunks in {} ms",
                (System.nanoTime() - started) / 1_000_000);
        index.indexTermsForSimilarity();
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        executor.execute(() -> {
            try {
                if (!index.hasTermFrequencies()) {
                    refresh();
                }
                if (!index.indexTermsForSimilarity()) {
                    log.warn("The database offers no trigram similarity (extension pg_trgm): search runs without "
                            + "typo tolerance");
                }
            } catch (RuntimeException e) {
                log.warn("The term frequencies could not be counted at startup", e);
            }
        });
    }

    private void refreshLogged() {
        try {
            refresh();
        } catch (RuntimeException e) {
            log.warn("The term frequencies could not be counted; searches use the previous ones", e);
        }
    }

    @Override
    public void destroy() {
        executor.shutdownNow();
    }
}
