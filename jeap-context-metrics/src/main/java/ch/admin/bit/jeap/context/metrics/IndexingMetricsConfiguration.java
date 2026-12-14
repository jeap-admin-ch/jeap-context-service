package ch.admin.bit.jeap.context.metrics;

import ch.admin.bit.jeap.context.domain.port.IndexingMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
public class IndexingMetricsConfiguration {

    @Bean
    IndexingMetrics micrometerIndexingMetrics(MeterRegistry registry) {
        return new MicrometerIndexingMetrics(registry);
    }
}
