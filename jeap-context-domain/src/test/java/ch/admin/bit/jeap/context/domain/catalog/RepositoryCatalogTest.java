package ch.admin.bit.jeap.context.domain.catalog;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.port.CatalogStore;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.IndexingMetrics;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.DiscoveredRepository;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The catalog against in-memory ports: what it knows after discoveries that succeed or fail, and when it removes a
 * repository from the index.
 */
class RepositoryCatalogTest {

    private static final String WVS = "github:Example-Services";

    private final FakeStore store = new FakeStore();
    private final AtomicReference<Object> answer = new AtomicReference<>(List.of());
    private final RepositoryDiscovery discovery = source -> {
        if (answer.get() instanceof RuntimeException e) {
            throw e;
        }
        if (answer.get() instanceof RepositoryDiscovery.Found found) {
            return found;
        }
        @SuppressWarnings("unchecked")
        List<DiscoveredRepository> repositories = (List<DiscoveredRepository>) answer.get();
        return RepositoryDiscovery.Found.of(repositories);
    };
    private final IndexRepository index = mock(IndexRepository.class);
    private final IndexingMetrics metrics = mock(IndexingMetrics.class);
    private final Set<String> indexed = new LinkedHashSet<>();

    RepositoryCatalogTest() {
        when(index.indexedRepositoryIds()).thenAnswer(invocation -> Set.copyOf(indexed));
        when(index.remove(anyString(), any())).thenAnswer(invocation -> indexed.remove(invocation.<String>getArgument(0)));
    }

    @Test
    void discovery_addsTheRepositoriesOfTheSource_afterTheConfiguredOnes() {
        RepositoryCatalog catalog = catalog(withSource());
        assertThat(catalog.repositoryIds()).containsExactly("handbook");

        answer.set(List.of(repository("portal"), repository("zoll")));
        List<SourceReport> reports = catalog.discover();

        assertThat(catalog.repositoryIds()).containsExactly("handbook", "wvs-portal", "wvs-zoll");
        assertThat(catalog.repository("wvs-zoll")).get().extracting(KnownRepository::source).isEqualTo(WVS);
        assertThat(catalog.repository("handbook")).get().extracting(KnownRepository::source)
                .isEqualTo(RepositoryCatalog.CONFIGURED);
        assertThat(catalog.isKnown("unknown")).isFalse();
        assertThat(catalog.isKnown(null)).isFalse();
        assertThat(reports).singleElement().satisfies(report -> {
            assertThat(report.lastOutcome()).isEqualTo("SUCCEEDED");
            assertThat(report.found()).isEqualTo(2);
            assertThat(report.included()).isEqualTo(2);
            assertThat(report.listedAt()).isEqualTo(store.now);
        });
        assertThat(store.saved.get(WVS).repositories()).hasSize(2);
        verify(metrics).discoveryCompleted(eq(WVS), eq("SUCCEEDED"), any());
        verify(metrics).discoveredRepositories(WVS, 2);
    }

    @Test
    void aFailedDiscovery_keepsTheLastListing_neverShrinkingTheCatalog() {
        RepositoryCatalog catalog = catalog(withSource());
        answer.set(List.of(repository("portal"), repository("zoll")));
        catalog.discover();
        Instant listedAt = store.now;
        store.advance(Duration.ofHours(1));

        answer.set(new RepositoryDiscovery.DiscoveryException("GitHub answered 502 to /installation/repositories"));
        List<SourceReport> reports = catalog.discover();

        assertThat(catalog.repositoryIds()).containsExactly("handbook", "wvs-portal", "wvs-zoll");
        assertThat(reports).singleElement().satisfies(report -> {
            assertThat(report.lastOutcome()).isEqualTo("FAILED");
            assertThat(report.lastError()).contains("502");
            assertThat(report.listedAt()).isEqualTo(listedAt);
            assertThat(report.included()).isEqualTo(2);
        });
        verify(metrics).discoveryCompleted(eq(WVS), eq("FAILED"), any());
    }

    @Test
    void atStartup_theStoredListingsAreKnown_beforeTheFirstDiscovery() {
        store.saved.put(WVS, new CatalogStore.Listing(Instant.parse("2026-11-04T23:17:00Z"),
                List.of(repository("portal"))));
        RepositoryCatalog catalog = catalog(withSource());

        catalog.afterSingletonsInstantiated();

        assertThat(catalog.repositoryIds()).containsExactly("handbook", "wvs-portal");
        assertThat(catalog.sources()).singleElement().satisfies(report -> {
            assertThat(report.listedAt()).isEqualTo(Instant.parse("2026-11-04T23:17:00Z"));
            assertThat(report.lastOutcome()).isNull();
        });
    }

    @Test
    void aFailedDiscovery_takesOverANewerListingStoredByAnotherInstance() {
        RepositoryCatalog catalog = catalog(withSource());
        answer.set(List.of(repository("portal")));
        catalog.discover();
        store.advance(Duration.ofHours(1));
        store.saved.put(WVS, new CatalogStore.Listing(store.now, List.of(repository("portal"),
                repository("new"))));

        answer.set(new RepositoryDiscovery.DiscoveryException("timeout"));
        catalog.discover();

        assertThat(catalog.repositoryIds()).containsExactly("handbook", "wvs-new", "wvs-portal");
    }

    @Test
    void aRepositoryThatDisappeared_isRemovedFromTheIndex_onlyAfterTheGracePeriod() {
        RepositoryCatalog catalog = catalog(withSource());
        answer.set(List.of(repository("portal"), repository("zoll")));
        catalog.discover();
        indexed.addAll(List.of("handbook", "wvs-portal", "wvs-zoll"));

        answer.set(List.of(repository("portal")));
        catalog.discover();
        store.advance(Duration.ofHours(23));
        catalog.discover();

        assertThat(catalog.isKnown("wvs-zoll")).isFalse();
        assertThat(store.missing).containsOnlyKeys("wvs-zoll");
        verify(index, never()).remove(anyString(), any());

        store.advance(Duration.ofHours(1));
        catalog.discover();

        verify(index).remove("wvs-zoll", Duration.ofHours(2));
        verify(metrics).repositoryRemoved();
        assertThat(indexed).containsExactly("handbook", "wvs-portal");
    }

    @Test
    void afterAFailedDiscovery_nothingIsRemoved_however_longItIsMissing() {
        RepositoryCatalog catalog = catalog(withSource("jeap.context.indexing.removal-grace", "0s"));
        answer.set(List.of(repository("portal")));
        catalog.discover();
        // a repository no longer configured, of no source
        indexed.addAll(List.of("handbook", "wvs-portal", "old-configured"));
        store.advance(Duration.ofDays(30));
        int markedBefore = store.markedMissing;

        answer.set(new RepositoryDiscovery.DiscoveryException("GitHub answered 401"));
        catalog.discover();

        verify(index, never()).remove(anyString(), any());
        assertThat(store.markedMissing).isEqualTo(markedBefore);
    }

    @Test
    void whileASourceWasNeverListed_nothingIsRemoved() {
        RepositoryCatalog catalog = catalog(withSource("jeap.context.indexing.removal-grace", "0s"));
        indexed.addAll(List.of("handbook", "wvs-portal"));
        answer.set(new RepositoryDiscovery.DiscoveryException("GitHub answered 404"));

        catalog.discover();
        store.advance(Duration.ofDays(30));
        catalog.discover();

        assertThat(catalog.repositoryIds()).containsExactly("handbook");
        verify(index, never()).remove(anyString(), any());
    }

    @Test
    void aRepositoryRemovedFromTheConfiguration_isRemovedAfterTheGracePeriod_withoutAnySource() {
        RepositoryCatalog catalog = catalog(properties());
        indexed.addAll(List.of("handbook", "old-configured"));

        catalog.discover();
        store.advance(Duration.ofHours(24));
        catalog.discover();

        verify(index).remove(eq("old-configured"), any());
        assertThat(indexed).containsExactly("handbook");
    }

    @Test
    void aRepositoryKnownAgain_isForgotten_andItsGracePeriodStartsAnew() {
        RepositoryCatalog catalog = catalog(withSource());
        indexed.addAll(List.of("handbook", "wvs-zoll"));
        answer.set(List.of());
        catalog.discover();
        Instant firstMissed = store.missing.get("wvs-zoll");
        store.advance(Duration.ofHours(20));

        answer.set(List.of(repository("zoll")));
        catalog.discover();
        assertThat(store.missing).isEmpty();

        store.advance(Duration.ofHours(10));
        answer.set(List.of(repository("portal")));
        catalog.discover();

        assertThat(store.missing.get("wvs-zoll")).isAfter(firstMissed);
        verify(index, never()).remove(anyString(), any());
    }

    @Test
    void anEmptyListing_ofASourceThatHadRepositories_countsAsFailed_andRemovesNothing() {
        RepositoryCatalog catalog = catalog(withSource("jeap.context.indexing.removal-grace", "0s"));
        answer.set(List.of(repository("portal"), repository("zoll")));
        catalog.discover();
        indexed.addAll(List.of("handbook", "wvs-portal", "wvs-zoll", "old-configured"));

        answer.set(List.of());
        List<SourceReport> reports = catalog.discover();

        assertThat(reports).singleElement().satisfies(report -> {
            assertThat(report.lastOutcome()).isEqualTo("FAILED");
            assertThat(report.lastError()).isEqualTo("The listing is empty, while the last one had 2 repositories");
            assertThat(report.included()).isEqualTo(2);
        });
        assertThat(catalog.repositoryIds()).containsExactly("handbook", "wvs-portal", "wvs-zoll");
        assertThat(store.saved.get(WVS).repositories()).hasSize(2);
        verify(metrics).discoveryCompleted(eq(WVS), eq("FAILED"), any());
        verify(index, never()).remove(anyString(), any());
    }

    @Test
    void anEmptyListing_isJudgedAgainstTheListingStoredByAnyInstance() {
        store.saved.put(WVS, new CatalogStore.Listing(store.now, List.of(repository("portal"))));
        // the stored listings are not taken over at startup, e.g. because the database could not be read then
        RepositoryCatalog catalog = catalog(withSource());

        answer.set(List.of());

        assertThat(catalog.discover()).singleElement().extracting(SourceReport::lastOutcome).isEqualTo("FAILED");
        assertThat(store.saved.get(WVS).repositories()).hasSize(1);
    }

    @Test
    void aSourceThatNeverHadRepositories_mayListNone() {
        RepositoryCatalog catalog = catalog(withSource("jeap.context.indexing.removal-grace", "0s"));
        indexed.addAll(List.of("handbook", "old-configured"));

        answer.set(List.of());
        List<SourceReport> reports = catalog.discover();

        assertThat(reports).singleElement().extracting(SourceReport::lastOutcome).isEqualTo("SUCCEEDED");
        verify(index).remove(eq("old-configured"), any());
    }

    @Test
    void repositoriesThatCannotBeCloned_areReportedAsSkipped() {
        RepositoryCatalog catalog = catalog(withSource());
        answer.set(new RepositoryDiscovery.Found(List.of(repository("portal")),
                List.of(new RepositoryDiscovery.Unavailable("offline", "its state is OFFLINE"))));

        List<SourceReport> reports = catalog.discover();

        assertThat(reports).singleElement().satisfies(report -> {
            assertThat(report.source()).isEqualTo(WVS);
            assertThat(report.kind()).isEqualTo("github");
            assertThat(report.name()).isEqualTo("Example-Services");
            assertThat(report.found()).isEqualTo(2);
            assertThat(report.included()).isEqualTo(1);
            assertThat(report.skipped()).containsExactly(new SourceReport.Skipped("offline", null,
                    "its state is OFFLINE"));
        });
        assertThat(store.saved.get(WVS).repositories()).extracting(DiscoveredRepository::name)
                .containsExactly("portal");
    }

    @Test
    void aRepositoryHeldByARun_isRemovedLater() {
        RepositoryCatalog catalog = catalog(properties("jeap.context.indexing.removal-grace", "0s"));
        indexed.addAll(List.of("handbook", "old-configured"));
        when(index.remove(eq("old-configured"), any())).thenReturn(false);

        catalog.discover();

        verify(metrics, never()).repositoryRemoved();
        assertThat(indexed).contains("old-configured");
    }

    private RepositoryCatalog catalog(IndexingProperties properties) {
        return new RepositoryCatalog(properties, discovery, store, index, metrics);
    }

    private static IndexingProperties withSource(String... more) {
        List<String> values = new ArrayList<>(List.of("jeap.context.sources[0].github-organisation", "Example-Services",
                "jeap.context.sources[0].id-prefix", "wvs"));
        values.addAll(List.of(more));
        return properties(values.toArray(String[]::new));
    }

    private static IndexingProperties properties(String... more) {
        Map<String, String> values = new HashMap<>();
        values.put("jeap.context.indexing.removal-grace", "24h");
        values.put("jeap.context.repositories[0].id", "handbook");
        values.put("jeap.context.repositories[0].uri", "https://example.org/handbook.git");
        for (int i = 0; i < more.length; i += 2) {
            values.put(more[i], more[i + 1]);
        }
        return new Binder(new MapConfigurationPropertySource(values)).bindOrCreate("jeap.context",
                IndexingProperties.class);
    }

    private static DiscoveredRepository repository(String name) {
        return new DiscoveredRepository(name, "https://github.com/Example-Services/wvs-" + name + ".git", "main", false,
                false);
    }

    /** The store, with a clock of its own - the database's. */
    private static final class FakeStore implements CatalogStore {
        private Instant now = Instant.parse("2026-11-05T12:00:00Z");
        private final Map<String, Listing> saved = new LinkedHashMap<>();
        private final Map<String, Instant> missing = new LinkedHashMap<>();
        private int markedMissing;

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Map<String, Listing> listings(Collection<String> sources) {
            Map<String, Listing> listings = new LinkedHashMap<>(saved);
            listings.keySet().retainAll(sources);
            return listings;
        }

        @Override
        public void removeUnconfiguredSources(Collection<String> configured) {
            saved.keySet().retainAll(configured);
        }

        @Override
        public Instant saveListing(String source, List<DiscoveredRepository> repositories) {
            saved.put(source, new Listing(now, repositories));
            return now;
        }

        @Override
        public Missing markMissing(Collection<String> repositoryIds) {
            markedMissing++;
            missing.keySet().retainAll(repositoryIds);
            repositoryIds.forEach(id -> missing.putIfAbsent(id, now));
            return new Missing(now, missing);
        }
    }
}
