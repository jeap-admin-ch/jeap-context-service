package ch.admin.bit.jeap.context.catalog;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.catalog.KnownRepository;
import ch.admin.bit.jeap.context.domain.catalog.RepositoryCatalog;
import ch.admin.bit.jeap.context.domain.catalog.SourceReport;
import ch.admin.bit.jeap.context.domain.indexing.IndexingService;
import ch.admin.bit.jeap.context.domain.port.RepositoryStatus;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.CatalogStore;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery;
import ch.admin.bit.jeap.context.domain.port.SearchFilters;
import ch.admin.bit.jeap.context.metrics.MicrometerIndexingMetrics;
import ch.admin.bit.jeap.context.domain.search.HybridSearchService;
import ch.admin.bit.jeap.context.testsupport.BitbucketStub;
import ch.admin.bit.jeap.context.testsupport.DiscoveryFixtures;
import ch.admin.bit.jeap.context.testsupport.GitHubStub;
import ch.admin.bit.jeap.context.testsupport.IndexingIntegrationTestBase;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static ch.admin.bit.jeap.context.testsupport.DiscoveryFixtures.LEDGER;
import static ch.admin.bit.jeap.context.testsupport.DiscoveryFixtures.REMOVABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Repositories discovered from a project the stand-in for a Bitbucket server lists ({@link BitbucketStub}) with
 * {@code file://} clone links of fixture repositories, next to the organisation of the stand-in for the GitHub API:
 * indexed like any other repository, reported with their kind, an id collision with the organisation reported, and an
 * empty listing taken for a failure, not for a project without repositories.
 */
class BitbucketDiscoveryIT extends IndexingIntegrationTestBase {

    @Autowired
    private RepositoryCatalog catalog;
    @Autowired
    private IndexingService indexingService;
    @Autowired
    private IndexRepository store;
    @Autowired
    private HybridSearchService searchService;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MockMvc mockMvc;

    @BeforeEach
    void listTheSources() {
        GitHubStub.reset();
        BitbucketStub.reset();
        catalog.discover();
    }

    @AfterEach
    void restoreTheSources() {
        GitHubStub.reset();
        BitbucketStub.reset();
        catalog.discover();
    }

    @Test
    void aRepositoryOfTheProject_isIndexedAtTheRemotesHead_andSearched() {
        KnownRepository ledger = catalog.repository(LEDGER).orElseThrow();
        assertThat(ledger.source()).isEqualTo(BitbucketStub.SOURCE);
        assertThat(ledger.repository().uri()).isEqualTo(DiscoveryFixtures.LEDGER_REPOSITORY.uri());
        // Bitbucket names no default branch: the remote's HEAD is indexed
        assertThat(ledger.repository().branch()).isNull();

        assertThat(indexingService.index(ledger.repository(), false))
                .isIn(IndexingService.Outcome.INDEXED, IndexingService.Outcome.UP_TO_DATE);

        RepositoryStatus status = store.status(List.of(LEDGER)).get(LEDGER);
        assertThat(status.activeRevision().branch()).isEqualTo("main");
        assertThat(searchService.search("apple harvest of every orchard row",
                new SearchFilters(List.of(LEDGER), null, null, null, null), 3))
                .first().satisfies(hit -> {
                    assertThat(hit.repositoryId()).isEqualTo(LEDGER);
                    assertThat(hit.path()).isEqualTo("README.md");
                });
    }

    @Test
    void theProject_isReportedWithItsKind_andTheIdTakenByTheOrganisation() throws Exception {
        mockMvc.perform(get("/api/sources").header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_READ)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].source").value(GitHubStub.SOURCE))
                .andExpect(jsonPath("$[1].source").value(BitbucketStub.SOURCE))
                .andExpect(jsonPath("$[1].kind").value("bitbucket"))
                .andExpect(jsonPath("$[1].name").value(BitbucketStub.PROJECT))
                .andExpect(jsonPath("$[1].lastOutcome").value("SUCCEEDED"))
                .andExpect(jsonPath("$[1].found").value(4))
                .andExpect(jsonPath("$[1].included").value(1))
                .andExpect(jsonPath("$[1].archived").value(1))
                .andExpect(jsonPath("$[1].skipped.length()").value(2))
                .andExpect(jsonPath("$[1].skipped[0].name").value(DiscoveryFixtures.OFFLINE_NAME))
                .andExpect(jsonPath("$[1].skipped[0].reason").value("its state is OFFLINE, not AVAILABLE"))
                .andExpect(jsonPath("$[1].skipped[1].name").value(DiscoveryFixtures.COPY_NAME))
                .andExpect(jsonPath("$[1].skipped[1].id").value(DiscoveryFixtures.SERVICE))
                .andExpect(jsonPath("$[1].skipped[1].reason")
                        .value("the id is taken by a repository of " + GitHubStub.SOURCE));
        mockMvc.perform(get("/api/repositories/" + LEDGER)
                        .header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_READ)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value(BitbucketStub.SOURCE));
        assertThat(catalog.repository(DiscoveryFixtures.SERVICE).orElseThrow().source())
                .isEqualTo(GitHubStub.SOURCE);
    }

    @Test
    void anotherReplicaReportsTheStoredListingAndUpdatesItsGauge(@Autowired IndexingProperties properties,
                                                                @Autowired CatalogStore catalogStore,
                                                                @Autowired RepositoryDiscovery discovery) {
        var registry = new SimpleMeterRegistry();
        var reader = new RepositoryCatalog(properties, discovery, catalogStore, store,
                new MicrometerIndexingMetrics(registry));
        try {
            reader.afterSingletonsInstantiated();
            var gauge = registry.get("jeap.context.discovery.repositories").tag("source", BitbucketStub.SOURCE).gauge();
            assertThat(gauge.value()).isEqualTo(1);

            BitbucketStub.remove(DiscoveryFixtures.LEDGER_NAME);
            SourceReport writer = catalog.discover().get(1);
            reader.refreshStoredListings();
            SourceReport replica = reader.sources().get(1);
            assertThat(replica.listedAt()).isEqualTo(writer.listedAt());
            assertThat(replica.found()).isEqualTo(3).isEqualTo(writer.found());
            assertThat(replica.skipped()).containsExactlyElementsOf(writer.skipped());
            assertThat(replica.skipped()).extracting(SourceReport.Skipped::name).contains(DiscoveryFixtures.OFFLINE_NAME);
            assertThat(gauge.value()).isEqualTo(0);

            BitbucketStub.remove(DiscoveryFixtures.OFFLINE_NAME);
            catalog.discover();
            reader.refreshStoredListings();
            assertThat(reader.sources().get(1).skipped()).extracting(SourceReport.Skipped::name)
                    .doesNotContain(DiscoveryFixtures.OFFLINE_NAME);
        } finally {
            reader.destroy();
            registry.close();
        }
    }

    @Test
    void anEmptyListing_ofAProjectThatHadRepositories_failsTheDiscovery_andRemovesNothing() {
        indexingService.index(catalog.repository(LEDGER).orElseThrow().repository(), false);
        // a repository of the organisation, missing for longer than the grace period
        indexingService.index(catalog.repository(REMOVABLE).orElseThrow().repository(), false);
        GitHubStub.remove(DiscoveryFixtures.REMOVABLE_NAME);
        catalog.discover();
        jdbc.update("UPDATE missing_repository SET missing_since = missing_since - interval '25 hours' "
                + "WHERE repository_id = ?", REMOVABLE);

        BitbucketStub.listNothing();
        List<SourceReport> reports = catalog.discover();

        assertThat(reports.get(1)).satisfies(report -> {
            assertThat(report.source()).isEqualTo(BitbucketStub.SOURCE);
            assertThat(report.lastOutcome()).isEqualTo("FAILED");
            assertThat(report.lastError()).isEqualTo("The listing is empty, while the last one had 3 repositories");
            assertThat(report.included()).isEqualTo(1);
        });
        assertThat(catalog.isKnown(LEDGER)).as("the last listing stays in use").isTrue();
        assertThat(store.indexedRepositoryIds()).as("nothing removed after a failed discovery")
                .contains(LEDGER, REMOVABLE);
    }
}
