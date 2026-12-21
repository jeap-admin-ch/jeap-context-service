# Scheduling

Many services run periodic jobs: a nightly export, a reminder sent every morning, an hourly cleanup. As soon as a
service runs with more than one replica, Spring's `@Scheduled` alone is not enough - every replica would run the job,
and the export would be sent three times. Acme Platform adds a distributed lock so that each run happens on exactly one
replica.

## Declaring a job

```java
@Scheduled(cron = "0 0 6 * * MON-FRI", zone = "Europe/Zurich")
@ClusterLock(name = "send-reminders", holdAtMost = "PT30M", holdAtLeast = "PT1M")
public void sendReminders() {
    reminders.sendDue();
}
```

When the trigger fires, every replica tries to acquire the lock named `send-reminders`. One succeeds and runs the job;
the others skip this run silently.

Always give the zone explicitly. Without it, the job runs in the container's zone, which is UTC, and shifts by an hour
twice a year relative to local time.

## How the lock works

The lock is a row in the table `scheduler_lock` of the service's own database: its name, the time until which it is
held, and the replica that holds it. Acquiring it is a single conditional update that only succeeds when the previous
lock has expired. No extra infrastructure is needed.

```yaml
acme:
  platform:
    scheduling:
      lock:
        table: scheduler_lock
        default-hold-at-most: 10m
```

### `holdAtMost`

If the replica running the job dies, it never releases the lock. `holdAtMost` bounds how long the lock stays held
in that case. Set it clearly above the longest expected run time: if a job is still running when the lock expires,
another replica may start the same job in parallel.

### `holdAtLeast`

Clocks of the replicas differ by a few milliseconds. A very short job could finish and release the lock before a
slower replica even tried, which would then run it a second time. `holdAtLeast` keeps the lock for a minimum time
to prevent this.

## Missed runs

A scheduled run is missed when no replica is up at the trigger time - during a deployment, for instance. Spring does
not catch up on missed triggers. For jobs where a missed run matters, record the last successful run and let the job
work on everything since then:

```java
Instant since = jobRuns.lastSuccess("daily-export").orElse(today().minus(1, DAYS));
export.from(since);
jobRuns.markSuccess("daily-export", now());
```

The platform's `JobRunRegistry` provides this table and logs a warning at startup for each job whose last success is
older than twice its interval.

## Long-running jobs

A job that runs for an hour holds a thread of the scheduler pool for an hour. The pool has
`acme.platform.scheduling.pool-size` threads (default 4); jobs beyond that wait. Split long work into batches and
commit after each, so that a job interrupted by a deployment resumes where it stopped instead of starting over.

## Observability

Each run is timed in `acme.scheduling.job.duration`, tagged with the job name and its outcome. A run skipped because
another replica held the lock is not counted; a job that never shows up in the meter has not run anywhere.
