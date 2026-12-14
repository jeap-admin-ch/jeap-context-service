package ch.admin.bit.jeap.context.web;

import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.testsupport.IndexingIntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every port of the domain has exactly one adapter in the assembled application. Adding a port can break the wiring
 * without a compile error; this enumerates the port package, so a new port is checked without being listed here.
 */
class IndexingServiceWiringIT extends IndexingIntegrationTestBase {

    @Autowired
    private ApplicationContext context;

    @Test
    void everyPort_hasExactlyOneAdapter() throws ClassNotFoundException {
        List<Class<?>> ports = ports();

        assertThat(ports).hasSizeGreaterThanOrEqualTo(4);
        for (Class<?> port : ports) {
            assertThat(context.getBeanNamesForType(port)).as("adapters of %s", port.getSimpleName()).hasSize(1);
        }
    }

    private static List<Class<?>> ports() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(
                    org.springframework.beans.factory.annotation.AnnotatedBeanDefinition definition) {
                return definition.getMetadata().isInterface() && definition.getMetadata().isIndependent();
            }
        };
        scanner.addIncludeFilter(new AssignableTypeFilter(Object.class));
        List<Class<?>> ports = new java.util.ArrayList<>();
        for (BeanDefinition definition : scanner.findCandidateComponents(IndexRepository.class.getPackageName())) {
            Class<?> type = Class.forName(definition.getBeanClassName());
            // a value a port hands back (an entry, a loader) is nested inside the port and is not a port itself
            if (type.getPackageName().equals(IndexRepository.class.getPackageName()) && !type.isMemberClass()) {
                ports.add(type);
            }
        }
        return ports;
    }
}
