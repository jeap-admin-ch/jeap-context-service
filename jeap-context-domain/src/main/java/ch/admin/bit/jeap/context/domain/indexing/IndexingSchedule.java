package ch.admin.bit.jeap.context.domain.indexing;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.scheduling.support.CronTrigger;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Indexes every configured repository on a schedule ({@code jeap.context.indexing.schedule}, a cron expression
 * evaluated in {@code jeap.context.indexing.schedule-zone}; nightly by default, {@code -} switches it off). Every
 * instance observes the cron. The database accepts one batch per scheduled instant.
 */
public class IndexingSchedule implements InitializingBean, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(IndexingSchedule.class);

    private final IndexingProperties properties;
    private final IndexingJobs jobs;
    private ThreadPoolTaskScheduler scheduler;

    public IndexingSchedule(IndexingProperties properties, IndexingJobs jobs) {
        this.properties = properties;
        this.jobs = jobs;
    }

    @Override
    public void afterPropertiesSet() {
        if (!properties.indexing().scheduled()) {
            log.info("Repositories are not indexed on a schedule");
            return;
        }
        String cron = properties.indexing().schedule();
        ZoneId zone = properties.indexing().scheduleZone();
        scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("indexing-schedule-");
        scheduler.initialize();
        var trigger = new CronTrigger(cron, zone);
        var tick = new AtomicReference<Instant>();
        scheduler.schedule(() -> jobs.submitAll(false, IndexingJobs.Trigger.SCHEDULE, tick.get()), context -> {
            var next = trigger.nextExecution(context);
            tick.set(next);
            return next;
        });
        log.info("Repositories are indexed on the schedule '{}' in {}, next at {}", cron, zone,
                CronExpression.parse(cron).next(ZonedDateTime.now(zone)));
    }

    @Override
    public void destroy() {
        if (scheduler != null) {
            scheduler.shutdown();
        }
    }
}
