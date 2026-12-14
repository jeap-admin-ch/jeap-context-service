package ch.admin.bit.jeap.context.domain.indexing;

import java.time.Duration;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Where the time of one indexing run goes. Each phase adds up the time of all its steps; the steps never overlap, so
 * the phases together take at most the duration of the run - what they leave out is the walk over the Git tree, the
 * file policy and the bookkeeping queries.
 */
final class RunPhases {

    /** The phases of a run, in the order they first occur. */
    enum Phase {
        /** Opening the snapshot: the shallow clone. */
        CLONE,
        /** Loading, decoding and chunking new files, and extracting their symbols. */
        READ,
        /** Calls of the embedding model. */
        EMBED,
        /** Inserting new files, their chunks and their symbols. */
        WRITE,
        /** Copying unchanged files from the active revision, with their chunks and symbols. */
        COPY,
        /** Recomputing the identifier terms of copied chunks. */
        TERMS,
        /** Publishing the revision. */
        PUBLISH;

        String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final LongSupplier nanoClock;
    private final Map<Phase, Long> nanos = new EnumMap<>(Phase.class);

    RunPhases(LongSupplier nanoClock) {
        this.nanoClock = nanoClock;
    }

    /** Runs a step of a phase and adds its time to the phase, also when it fails. */
    <T> T time(Phase phase, Supplier<T> step) {
        long started = nanoClock.getAsLong();
        try {
            return step.get();
        } finally {
            add(phase, nanoClock.getAsLong() - started);
        }
    }

    /** Runs a step of a phase and adds its time to the phase, also when it fails. */
    void run(Phase phase, Runnable step) {
        time(phase, () -> {
            step.run();
            return null;
        });
    }

    private void add(Phase phase, long elapsed) {
        nanos.merge(phase, Math.max(0, elapsed), Long::sum);
    }

    /** The phases the run reached, in their order, with their time. */
    Map<String, Duration> reached() {
        Map<String, Duration> reached = new LinkedHashMap<>();
        nanos.forEach((phase, elapsed) -> reached.put(phase.id(), Duration.ofNanos(elapsed)));
        return reached;
    }

    /** All phases with their time, those not reached with none: {@code clone 0.9 s, read 1.2 s, ...}. */
    String all() {
        return format(Stream.of(Phase.values()));
    }

    /** The phases the run reached: {@code clone 0.9 s, read 0.1 s}; empty if it reached none. */
    String ofReached() {
        return format(nanos.keySet().stream());
    }

    private String format(Stream<Phase> phases) {
        return phases.map(phase -> String.format(Locale.ROOT, "%s %.1f s", phase.id(),
                        nanos.getOrDefault(phase, 0L) / 1e9))
                .collect(Collectors.joining(", "));
    }
}
