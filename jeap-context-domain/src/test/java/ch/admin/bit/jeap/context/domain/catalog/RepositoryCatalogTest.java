package ch.admin.bit.jeap.context.domain.catalog;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.port.CatalogStore;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.IndexingMetrics;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.DiscoveredRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The catalog against in-memory ports: what it knows after discoveries that succeed or fail, and when it removes a
 * repository from the index.
 */
class RepositoryCatalogTest {

    private static final String SHOP = "github:Example-Services";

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
        when(index.remove(anyString(), any(), any())).thenAnswer(invocation -> removal(indexed.remove(invocation.<String>getArgument(0))));
    }

    @Test
    void discovery_addsTheRepositoriesOfTheSource_afterTheConfiguredOnes() {
        RepositoryCatalog catalog = catalog(withSource());
        assertThat(catalog.repositoryIds()).containsExactly("handbook");

        answer.set(List.of(repository("portal"), repository("stock")));
        List<SourceReport> reports = catalog.discover();

        assertThat(catalog.repositoryIds()).containsExactly("handbook", "shop-portal", "shop-stock");
        assertThat(catalog.repository("shop-stock")).get().extracting(KnownRepository::source).isEqualTo(SHOP);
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
        assertThat(store.saved.get(SHOP).repositories()).hasSize(2);
        verify(metrics).discoveryCompleted(eq(SHOP), eq("SUCCEEDED"), any());
        verify(metrics).discoveredRepositories(SHOP, 2);
    }

    @Test
    void survivingReplicaWithoutSourcesTakesOverDueRemovalWithCronDisabled() {
        var settings = properties("jeap.context.indexing.schedule", "-");
        var executor = mock(ScheduledExecutorService.class);
        var survivor = new RepositoryCatalog(settings, discovery, store, index, metrics, executor);
        survivor.onApplicationEvent(null);
        var refresh = ArgumentCaptor.forClass(Runnable.class);
        verify(executor).scheduleWithFixedDelay(refresh.capture(), eq(1L), eq(1L), eq(TimeUnit.MINUTES));

        var first = catalog(settings);
        indexed.add("retired");
        first.discover();
        first.destroy();
        refresh.getValue().run();
        verify(executor, never()).schedule(any(Runnable.class), anyLong(), any());
        store.advance(Duration.ofHours(24));
        refresh.getValue().run();
        var cleanup = ArgumentCaptor.forClass(Runnable.class);
        verify(executor).schedule(cleanup.capture(), anyLong(), eq(TimeUnit.MILLISECONDS));
        cleanup.getValue().run();
        assertThat(indexed).isEmpty();
    }

    @Test
    void partialDiscoveryRestartsGraceOnlyForConfirmedRepositories() {
        var settings = withSource("jeap.context.sources[1].github-organisation", "Other");
        var other = new AtomicReference<List<DiscoveredRepository>>(List.of(repository("cached")));
        RepositoryDiscovery sources = source -> {
            if (SHOP.equals(source.key())) {
                return discovery.list(source);
            }
            if (other.get() == null) {
                throw new RepositoryDiscovery.DiscoveryException("unavailable");
            }
            return RepositoryDiscovery.Found.of(other.get());
        };
        var catalog = new RepositoryCatalog(settings, sources, store, index, metrics);
        indexed.add("shop-portal");
        answer.set(List.of(repository("stock")));
        catalog.discover();
        store.missing.put("other-cached", store.now);
        store.advance(Duration.ofHours(23));
        answer.set(List.of(repository("portal")));
        other.set(null);
        catalog.discover();
        assertThat(store.missing).containsOnlyKeys("other-cached");

        store.advance(Duration.ofHours(2));
        other.set(List.of(repository("cached")));
        answer.set(List.of(repository("stock")));
        catalog.discover();
        assertThat(indexed).contains("shop-portal");
        assertThat(store.missing).containsEntry("shop-portal", store.now);
        catalog.destroy();
    }

    @Test
    void jobSubmittedByAStaleReplicaStartsGraceAfterRefreshWithoutCron() {
        var settings = withSource("jeap.context.indexing.schedule", "-");
        var writer = catalog(settings);
        var executor = mock(ScheduledExecutorService.class);
        var reader = new RepositoryCatalog(settings, discovery, store, index, metrics, executor);
        var callbacks = new ArrayDeque<Runnable>();
        when(executor.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS))).thenAnswer(call -> {
            callbacks.add(call.getArgument(0, Runnable.class));
            return mock(ScheduledFuture.class);
        });
        answer.set(List.of(repository("stock"), repository("portal")));
        writer.discover();
        reader.afterSingletonsInstantiated();
        reader.onApplicationEvent(null);
        var refresh = ArgumentCaptor.forClass(Runnable.class);
        verify(executor).scheduleWithFixedDelay(refresh.capture(), eq(1L), eq(1L), eq(TimeUnit.MINUTES));

        answer.set(List.of(repository("portal")));
        writer.discover();
        assertThat(store.missing).isEmpty();
        var late = reader.repository("shop-stock").orElseThrow().id();
        indexed.add(late);
        store.queued.add(late);

        refresh.getValue().run();
        assertThat(reader.isKnown(late)).isFalse();
        callbacks.remove().run();
        assertThat(store.missing).containsEntry(late, store.now);
        assertThat(indexed).contains(late);
        store.advance(Duration.ofHours(24));
        callbacks.remove().run();
        assertThat(indexed).doesNotContain(late);
        reader.destroy();
        writer.destroy();
    }

    @Test
    void idleReplicaPicksUpAddedAndRemovedRepositoriesFromTheSharedStore() {
        var writer = catalog(withSource());
        var executor = mock(ScheduledExecutorService.class);
        var reader = new RepositoryCatalog(withSource(), discovery, store, index, metrics, executor);
        answer.set(List.of(repository("old")));
        writer.discover();
        reader.afterSingletonsInstantiated();
        reader.onApplicationEvent(null);
        var refresh = ArgumentCaptor.forClass(Runnable.class);
        verify(executor).scheduleWithFixedDelay(refresh.capture(), eq(1L), eq(1L), eq(TimeUnit.MINUTES));
        answer.set(List.of(repository("new")));
        writer.discover();
        refresh.getValue().run();
        assertThat(reader.repositoryIds()).containsExactly("handbook", "shop-new");
    }

    @Test
    void removalCallbackSchedulesTheRemainingDeadline() {
        var executor = mock(ScheduledExecutorService.class);
        doReturn(mock(ScheduledFuture.class)).when(executor)
                .schedule(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS));
        var catalog = new RepositoryCatalog(properties(), discovery, store, index, metrics, executor);
        indexed.add("first");
        catalog.discover();
        store.advance(Duration.ofHours(12));
        indexed.add("second");
        catalog.discover();
        var callback = ArgumentCaptor.forClass(Runnable.class);
        verify(executor).schedule(callback.capture(), eq(Duration.ofHours(24).plusSeconds(5).toMillis()),
                eq(TimeUnit.MILLISECONDS));
        store.advance(Duration.ofHours(12));
        callback.getValue().run();
        assertThat(indexed).containsExactly("second");
        verify(executor).schedule(callback.capture(), eq(Duration.ofHours(12).plusSeconds(5).toMillis()),
                eq(TimeUnit.MILLISECONDS));
        store.advance(Duration.ofHours(12));
        callback.getValue().run();
        assertThat(indexed).isEmpty();
    }

    @Test
    void aFailedDiscovery_keepsTheLastListing_neverShrinkingTheCatalog() {
        RepositoryCatalog catalog = catalog(withSource());
        answer.set(List.of(repository("portal"), repository("stock")));
        catalog.discover();
        Instant listedAt = store.now;
        store.advance(Duration.ofHours(1));

        answer.set(new RepositoryDiscovery.DiscoveryException("GitHub answered 502 to /installation/repositories"));
        List<SourceReport> reports = catalog.discover();

        assertThat(catalog.repositoryIds()).containsExactly("handbook", "shop-portal", "shop-stock");
        assertThat(reports).singleElement().satisfies(report -> {
            assertThat(report.lastOutcome()).isEqualTo("FAILED");
            assertThat(report.lastError()).contains("502");
            assertThat(report.listedAt()).isEqualTo(listedAt);
            assertThat(report.included()).isEqualTo(2);
        });
        verify(metrics).discoveryCompleted(eq(SHOP), eq("FAILED"), any());
    }

    @Test
    void atStartup_theStoredListingsAreKnown_beforeTheFirstDiscovery() {
        store.saved.put(SHOP, new CatalogStore.Listing(Instant.parse("2026-11-04T23:17:00Z"),
                List.of(repository("portal"))));
        RepositoryCatalog catalog = catalog(withSource());

        catalog.afterSingletonsInstantiated();

        assertThat(catalog.repositoryIds()).containsExactly("handbook", "shop-portal");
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
        store.saved.put(SHOP, new CatalogStore.Listing(store.now, List.of(repository("portal"),
                repository("new"))));

        answer.set(new RepositoryDiscovery.DiscoveryException("timeout"));
        catalog.discover();

        assertThat(catalog.repositoryIds()).containsExactly("handbook", "shop-new", "shop-portal");
    }

    @Test
    void aRepositoryThatDisappeared_isRemovedFromTheIndex_onlyAfterTheGracePeriod() {
        RepositoryCatalog catalog = catalog(withSource());
        answer.set(List.of(repository("portal"), repository("stock")));
        catalog.discover();
        indexed.addAll(List.of("handbook", "shop-portal", "shop-stock"));

        answer.set(List.of(repository("portal")));
        catalog.discover();
        store.advance(Duration.ofHours(23));
        catalog.discover();

        assertThat(catalog.isKnown("shop-stock")).isFalse();
        assertThat(store.missing).containsOnlyKeys("shop-stock");
        verify(index, never()).remove(anyString(), any(), any());

        store.advance(Duration.ofHours(1));
        catalog.discover();

        verify(index).remove(eq("shop-stock"), any(), eq(Duration.ofHours(2)));
        verify(metrics).repositoryRemoved();
        assertThat(indexed).containsExactly("handbook", "shop-portal");
    }

    @Test
    void aRemoval_isHandedToTheListener_withTheBatchesItEnded() {
        RepositoryCatalog catalog = catalog(withSource());
        answer.set(List.of(repository("portal"), repository("stock")));
        catalog.discover();
        indexed.addAll(List.of("handbook", "shop-portal", "shop-stock"));
        List<IndexRepository.Removal> removals = new java.util.ArrayList<>();
        catalog.onRemoval(removals::add);
        var ended = new IndexRepository.Removal(true, List.of(
                new ch.admin.bit.jeap.context.domain.port.IndexingQueue.CompletedBatch("scheduled", Duration.ofMinutes(3), true)));
        when(index.remove(eq("shop-stock"), any(), any())).thenReturn(ended);

        answer.set(List.of(repository("portal")));
        catalog.discover();
        store.advance(Duration.ofHours(24));
        catalog.discover();

        assertThat(removals).containsExactly(ended);
        verify(metrics).repositoryRemoved();
    }

    @Test
    void afterAFailedDiscovery_nothingIsRemoved_however_longItIsMissing() {
        RepositoryCatalog catalog = catalog(withSource("jeap.context.indexing.removal-grace", "0s"));
        answer.set(List.of(repository("portal")));
        catalog.discover();
        // a repository no longer configured, of no source
        indexed.addAll(List.of("handbook", "shop-portal", "old-configured"));
        store.advance(Duration.ofDays(30));
        int markedBefore = store.markedMissing;

        answer.set(new RepositoryDiscovery.DiscoveryException("GitHub answered 401"));
        catalog.discover();

        verify(index, never()).remove(anyString(), any(), any());
        assertThat(store.markedMissing).isEqualTo(markedBefore);
    }

    @Test
    void whileASourceWasNeverListed_nothingIsRemoved() {
        RepositoryCatalog catalog = catalog(withSource("jeap.context.indexing.removal-grace", "0s"));
        indexed.addAll(List.of("handbook", "shop-portal"));
        answer.set(new RepositoryDiscovery.DiscoveryException("GitHub answered 404"));

        catalog.discover();
        store.advance(Duration.ofDays(30));
        catalog.discover();

        assertThat(catalog.repositoryIds()).containsExactly("handbook");
        verify(index, never()).remove(anyString(), any(), any());
    }

    @Test
    void aRepositoryRemovedFromTheConfiguration_isRemovedAfterTheGracePeriod_withoutAnySource() {
        RepositoryCatalog catalog = catalog(properties());
        indexed.addAll(List.of("handbook", "old-configured"));

        catalog.discover();
        store.advance(Duration.ofHours(24));
        catalog.discover();

        verify(index).remove(eq("old-configured"), any(), any());
        assertThat(indexed).containsExactly("handbook");
    }

    @Test
    void aRepositoryKnownAgain_isForgotten_andItsGracePeriodStartsAnew() {
        RepositoryCatalog catalog = catalog(withSource());
        indexed.addAll(List.of("handbook", "shop-stock"));
        answer.set(List.of());
        catalog.discover();
        Instant firstMissed = store.missing.get("shop-stock");
        store.advance(Duration.ofHours(20));

        answer.set(List.of(repository("stock")));
        catalog.discover();
        assertThat(store.missing).isEmpty();

        store.advance(Duration.ofHours(10));
        answer.set(List.of(repository("portal")));
        catalog.discover();

        assertThat(store.missing.get("shop-stock")).isAfter(firstMissed);
        verify(index, never()).remove(anyString(), any(), any());
    }

    @Test
    void anEmptyListing_ofASourceThatHadRepositories_countsAsFailed_andRemovesNothing() {
        RepositoryCatalog catalog = catalog(withSource("jeap.context.indexing.removal-grace", "0s"));
        answer.set(List.of(repository("portal"), repository("stock")));
        catalog.discover();
        indexed.addAll(List.of("handbook", "shop-portal", "shop-stock", "old-configured"));

        answer.set(List.of());
        List<SourceReport> reports = catalog.discover();

        assertThat(reports).singleElement().satisfies(report -> {
            assertThat(report.lastOutcome()).isEqualTo("FAILED");
            assertThat(report.lastError()).isEqualTo("The listing is empty, while the last one had 2 repositories");
            assertThat(report.included()).isEqualTo(2);
        });
        assertThat(catalog.repositoryIds()).containsExactly("handbook", "shop-portal", "shop-stock");
        assertThat(store.saved.get(SHOP).repositories()).hasSize(2);
        verify(metrics).discoveryCompleted(eq(SHOP), eq("FAILED"), any());
        verify(index, never()).remove(anyString(), any(), any());
    }

    @Test
    void anEmptyListing_isJudgedAgainstTheListingStoredByAnyInstance() {
        store.saved.put(SHOP, new CatalogStore.Listing(store.now, List.of(repository("portal"))));
        // the stored listings are not taken over at startup, e.g. because the database could not be read then
        RepositoryCatalog catalog = catalog(withSource());

        answer.set(List.of());

        assertThat(catalog.discover()).singleElement().extracting(SourceReport::lastOutcome).isEqualTo("FAILED");
        assertThat(store.saved.get(SHOP).repositories()).hasSize(1);
    }

    @Test
    void aSourceThatNeverHadRepositories_mayListNone() {
        RepositoryCatalog catalog = catalog(withSource("jeap.context.indexing.removal-grace", "0s"));
        indexed.addAll(List.of("handbook", "old-configured"));

        answer.set(List.of());
        List<SourceReport> reports = catalog.discover();

        assertThat(reports).singleElement().extracting(SourceReport::lastOutcome).isEqualTo("SUCCEEDED");
        verify(index).remove(eq("old-configured"), any(), any());
    }

    @Test
    void repositoriesThatCannotBeCloned_areReportedAsSkipped() {
        RepositoryCatalog catalog = catalog(withSource());
        answer.set(new RepositoryDiscovery.Found(List.of(repository("portal")),
                List.of(new RepositoryDiscovery.Unavailable("offline", "its state is OFFLINE"))));

        List<SourceReport> reports = catalog.discover();

        assertThat(reports).singleElement().satisfies(report -> {
            assertThat(report.source()).isEqualTo(SHOP);
            assertThat(report.kind()).isEqualTo("github");
            assertThat(report.name()).isEqualTo("Example-Services");
            assertThat(report.found()).isEqualTo(2);
            assertThat(report.included()).isEqualTo(1);
            assertThat(report.skipped()).containsExactly(new SourceReport.Skipped("offline", null,
                    "its state is OFFLINE"));
        });
        assertThat(store.saved.get(SHOP).repositories()).extracting(DiscoveredRepository::name)
                .containsExactly("portal");
    }

    @Test
    void removalRetriesAfterAFailedDiscoveryAndABusyLease_withoutCron() {
        var executor = mock(ScheduledExecutorService.class);
        var callbacks = new ArrayDeque<Runnable>();
        when(executor.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS))).thenAnswer(call -> {
            assertThat(call.<Long>getArgument(1)).isBetween(1000L, minutesPlusSlack(2));
            callbacks.add(call.getArgument(0, Runnable.class));
            return mock(ScheduledFuture.class);
        });
        var settings = withSource("jeap.context.indexing.removal-grace", "10s", "jeap.context.indexing.schedule", "-");
        var catalog = new RepositoryCatalog(settings, discovery, store, index, metrics, executor);
        indexed.add("old-configured");
        catalog.discover();
        store.advance(Duration.ofSeconds(15));

        answer.set(new RepositoryDiscovery.DiscoveryException("source unavailable"));
        callbacks.remove().run();
        verify(index, never()).remove(anyString(), any(), any());

        answer.set(List.of(repository("portal")));
        when(index.remove(eq("old-configured"), any(), any())).thenReturn(IndexRepository.Removal.NOT_REMOVED)
                .thenAnswer(call -> removal(indexed.remove("old-configured")));
        callbacks.remove().run();
        assertThat(indexed).contains("old-configured");
        verify(metrics, never()).repositoryRemoved();

        callbacks.remove().run();
        assertThat(indexed).isEmpty();
        verify(metrics).repositoryRemoved();
        assertThat(callbacks).isEmpty();
    }

    @Test
    void removalRetriesBackOffAcrossFailedDiscoveryAndBlockedRemoval() {
        var executor = mock(ScheduledExecutorService.class);
        var callbacks = new ArrayDeque<Runnable>();
        var delays = new ArrayList<Long>();
        when(executor.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS))).thenAnswer(call -> {
            delays.add(call.<Long>getArgument(1));
            callbacks.add(call.getArgument(0, Runnable.class));
            var pending = mock(ScheduledFuture.class);
            when(pending.getDelay(TimeUnit.MILLISECONDS)).thenReturn(call.getArgument(1, Long.class));
            return pending;
        });
        var settings = withSource("jeap.context.indexing.removal-grace", "10s", "jeap.context.indexing.schedule", "-");
        var catalog = new RepositoryCatalog(settings, discovery, store, index, metrics, executor);
        catalog.onApplicationEvent(null);
        var refresh = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        verify(executor).scheduleWithFixedDelay(refresh.capture(), eq(1L), eq(1L), eq(TimeUnit.MINUTES));
        indexed.add("old-configured");
        answer.set(List.of(repository("portal")));
        catalog.discover();
        store.advance(Duration.ofSeconds(15));
        delays.clear();

        answer.set(new RepositoryDiscovery.DiscoveryException("source unavailable"));
        for (int i = 0; i < 3; i++) {
            callbacks.remove().run();
        }
        assertThat(delays).containsExactly(minutesPlusSlack(1), minutesPlusSlack(2), minutesPlusSlack(4));

        answer.set(List.of(repository("portal")));
        when(index.remove(eq("old-configured"), any(), any())).thenReturn(IndexRepository.Removal.NOT_REMOVED);
        callbacks.remove().run();
        callbacks.remove().run();
        refresh.getValue().run();
        assertThat(delays).endsWith(minutesPlusSlack(8), minutesPlusSlack(16));
    }

    @Test
    void aStartupDiscoveryWhoseSourceFails_isRetried_andThenMarksWhatIsMissing() {
        var executor = mock(ScheduledExecutorService.class);
        var callbacks = new ArrayDeque<Runnable>();
        var delays = new ArrayList<Long>();
        doAnswer(call -> callbacks.add(call.getArgument(0, Runnable.class))).when(executor).execute(any(Runnable.class));
        when(executor.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS))).thenAnswer(call -> {
            delays.add(call.<Long>getArgument(1));
            callbacks.add(call.getArgument(0, Runnable.class));
            return mock(ScheduledFuture.class);
        });
        var settings = withSource("jeap.context.indexing.schedule", "-");
        var catalog = new RepositoryCatalog(settings, discovery, store, index, metrics, executor);
        indexed.add("old-configured");
        answer.set(new RepositoryDiscovery.DiscoveryException("source unavailable"));

        catalog.onApplicationEvent(null);
        callbacks.remove().run();
        assertThat(store.missing).isEmpty();
        assertThat(delays).containsExactly(minutesPlusSlack(1));

        answer.set(List.of(repository("portal")));
        callbacks.remove().run();
        assertThat(store.missing).containsOnlyKeys("old-configured");
    }

    @Test
    void theRemovalRetryDelay_isCappedAtOneHour() {
        assertThat(RepositoryCatalog.removalRetryDelay(0)).isEqualTo(Duration.ofMinutes(1));
        assertThat(RepositoryCatalog.removalRetryDelay(5)).isEqualTo(Duration.ofMinutes(32));
        assertThat(RepositoryCatalog.removalRetryDelay(6)).isEqualTo(Duration.ofHours(1));
        assertThat(RepositoryCatalog.removalRetryDelay(Integer.MAX_VALUE)).isEqualTo(Duration.ofHours(1));
    }

    private static long minutesPlusSlack(int minutes) {
        return Duration.ofMinutes(minutes).plusSeconds(5).toMillis();
    }

    @Test
    void refreshingTheSameListingInDatabaseOrderPreservesUnavailableRepositories() {
        var catalog = catalog(properties("jeap.context.sources[0].bitbucket-project", "SHOP",
                "jeap.context.sources[0].api-url", "https://example.org"));
        var portal = repository("portal");
        var stock = repository("stock");
        answer.set(new RepositoryDiscovery.Found(List.of(stock, portal),
                List.of(new RepositoryDiscovery.Unavailable("offline", "its state is OFFLINE"))));
        var reports = catalog.discover();
        assertThat(reports).singleElement().satisfies(report -> {
            assertThat(report.found()).isEqualTo(3);
            assertThat(report.skipped()).containsExactly(new SourceReport.Skipped("offline", null, "its state is OFFLINE"));
        });

        store.saved.put(reports.getFirst().source(), new CatalogStore.Listing(store.now, List.of(portal, stock),
                List.of(new RepositoryDiscovery.Unavailable("offline", "its state is OFFLINE"))));
        catalog.refreshStoredListings();

        assertThat(catalog.sources()).isEqualTo(reports);
    }

    @Test
    void refreshingDropsRepositoriesOfADeletedSource() {
        var catalog = catalog(withSource());
        answer.set(List.of(repository("portal")));
        catalog.discover();
        assertThat(catalog.isKnown("shop-portal")).isTrue();

        store.saved.clear();
        catalog.refreshStoredListings();

        assertThat(catalog.repositoryIds()).containsExactly("handbook");
        assertThat(catalog.sources().getFirst().included()).isZero();
    }

    private RepositoryCatalog catalog(IndexingProperties properties) {
        return new RepositoryCatalog(properties, discovery, store, index, metrics);
    }

    private static IndexingProperties withSource(String... more) {
        List<String> values = new ArrayList<>(List.of("jeap.context.sources[0].github-organisation", "Example-Services",
                "jeap.context.sources[0].id-prefix", "shop"));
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
        return new DiscoveredRepository(name, "https://github.com/Example-Services/shop-" + name + ".git", "main", false,
                false);
    }

    /** The store, with a clock of its own - the database's. */
    private static final class FakeStore implements CatalogStore {
        private Instant now = Instant.parse("2026-11-05T12:00:00Z");
        private final Map<String, Listing> saved = new LinkedHashMap<>();
        private final Map<String, Instant> missing = new LinkedHashMap<>();
        private final Set<String> queued = new LinkedHashSet<>();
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
        public Optional<Instant> reconcileSources(Collection<String> configured, Duration grace, boolean discoveryComplete) {
            return Optional.empty();
        }

        @Override
        public Listing saveListing(String source, RepositoryDiscovery.Found found) {
            var listing = new Listing(now, found.repositories(), found.unavailable());
            saved.put(source, listing);
            return listing;
        }

        @Override
        public boolean needsReconciliation(Duration grace, Collection<String> knownRepositoryIds) {
            return missing.values().stream().anyMatch(since -> !since.plus(grace).isAfter(now))
                    || queued.stream().anyMatch(id -> !knownRepositoryIds.contains(id) && !missing.containsKey(id));
        }

        @Override
        public void clearMissing(Collection<String> repositoryIds) {
            missing.keySet().removeAll(repositoryIds);
        }

        @Override
        public Missing markMissing(Collection<String> repositoryIds) {
            markedMissing++;
            missing.keySet().retainAll(repositoryIds);
            repositoryIds.forEach(id -> missing.putIfAbsent(id, now));
            return new Missing(now, missing);
        }
    }

    private static IndexRepository.Removal removal(boolean removed) {
        return removed ? new IndexRepository.Removal(true, List.of()) : IndexRepository.Removal.NOT_REMOVED;
    }
}
