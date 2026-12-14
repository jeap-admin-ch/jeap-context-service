package ch.admin.bit.jeap.context.domain.indexing;

import ch.admin.bit.jeap.context.domain.indexing.RunPhases.Phase;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RunPhasesTest {

    /** A clock that only moves when a step says so. */
    private final AtomicLong now = new AtomicLong();
    private final RunPhases phases = new RunPhases(now::get);

    @Test
    void eachPhase_addsUpTheTimeOfItsSteps() {
        phases.run(Phase.CLONE, () -> advance(900));
        phases.time(Phase.READ, () -> advance(200));
        phases.run(Phase.EMBED, () -> advance(1300));
        phases.time(Phase.READ, () -> advance(1000));
        now.addAndGet(5_000_000_000L); // between the steps: not part of any phase

        assertThat(phases.reached()).containsExactly(
                java.util.Map.entry("clone", Duration.ofMillis(900)),
                java.util.Map.entry("read", Duration.ofMillis(1200)),
                java.util.Map.entry("embed", Duration.ofMillis(1300)));
    }

    @Test
    void theLogLists_allPhasesInTheirOrder_orThoseReached() {
        phases.run(Phase.COPY, () -> advance(37_849));
        phases.run(Phase.CLONE, () -> advance(940));

        assertThat(phases.all()).isEqualTo(
                "clone 0.9 s, read 0.0 s, embed 0.0 s, write 0.0 s, copy 37.8 s, terms 0.0 s, publish 0.0 s");
        assertThat(phases.ofReached()).isEqualTo("clone 0.9 s, copy 37.8 s");
        assertThat(new RunPhases(now::get).ofReached()).isEmpty();
    }

    @Test
    void aFailingStep_countsForItsPhase_andItsResultIsReturnedOtherwise() {
        assertThatThrownBy(() -> phases.run(Phase.WRITE, () -> {
            advance(400);
            throw new IllegalStateException("database gone");
        })).hasMessage("database gone");
        assertThat(phases.time(Phase.PUBLISH, () -> 42)).isEqualTo(42);

        assertThat(phases.reached()).containsEntry("write", Duration.ofMillis(400)).containsKey("publish");
    }

    @Test
    void aClockGoingBackwards_neverGivesANegativeTime() {
        phases.run(Phase.TERMS, () -> now.addAndGet(-1_000));

        assertThat(phases.reached()).containsEntry("terms", Duration.ZERO);
    }

    private Object advance(long millis) {
        now.addAndGet(millis * 1_000_000);
        return null;
    }
}
