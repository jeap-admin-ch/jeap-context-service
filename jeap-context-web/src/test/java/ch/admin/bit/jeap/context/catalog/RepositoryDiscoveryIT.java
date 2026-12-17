package ch.admin.bit.jeap.context.catalog;

import ch.admin.bit.jeap.context.domain.IndexingProperties.Repository;
import ch.admin.bit.jeap.context.domain.catalog.KnownRepository;
import ch.admin.bit.jeap.context.domain.catalog.RepositoryCatalog;
import ch.admin.bit.jeap.context.domain.catalog.SourceReport;
import ch.admin.bit.jeap.context.domain.indexing.IndexingService;
import ch.admin.bit.jeap.context.domain.port.CatalogStore;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.IndexingQueue;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery;
import ch.admin.bit.jeap.context.domain.port.RepositoryStatus;
import ch.admin.bit.jeap.context.domain.port.SearchFilters;
import ch.admin.bit.jeap.context.domain.search.HybridSearchService;
import ch.admin.bit.jeap.context.testsupport.BitbucketStub;
import ch.admin.bit.jeap.context.testsupport.DiscoveryFixtures;
import ch.admin.bit.jeap.context.testsupport.Fixtures;
import ch.admin.bit.jeap.context.testsupport.GitHubStub;
import ch.admin.bit.jeap.context.testsupport.IndexingIntegrationTestBase;
import ch.admin.bit.jeap.mcp.test.McpTestClient;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static ch.admin.bit.jeap.context.testsupport.DiscoveryFixtures.EMPTY;
import static ch.admin.bit.jeap.context.testsupport.DiscoveryFixtures.REMOVABLE;
import static ch.admin.bit.jeap.context.testsupport.DiscoveryFixtures.SERVICE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Repositories discovered from an organisation the stand-in for the GitHub API lists ({@link GitHubStub}) with
 * {@code file://} clone URLs of fixture repositories: known to the catalog, the API and the tools, indexed like
 * configured ones, and removed from the index once they have been gone from the listing for the grace period.
 */
class RepositoryDiscoveryIT extends IndexingIntegrationTestBase {

    @Autowired
    private RepositoryCatalog catalog;
    @Autowired
    private IndexingService indexingService;
    @Autowired
    private IndexRepository store;
    @Autowired
    private HybridSearchService searchService;
    @Autowired
    private IndexingQueue queue;
    @Autowired
    private CatalogStore catalogStore;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private MeterRegistry meterRegistry;

    @BeforeEach
    void listTheOrganisation() {
        GitHubStub.reset();
        BitbucketStub.reset();
        catalog.discover();
    }

    @AfterEach
    void restoreTheOrganisation() {
        GitHubStub.reset();
        BitbucketStub.reset();
        catalog.discover();
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void sourceRemovalGraceStartsWhenTheSourceIsFirstMissingAndResetsWhenConfiguredAgain() {
        String source = "github:retired";
        var configured = jdbc.queryForList("SELECT source FROM discovery_source", String.class);
        var grace = Duration.ofMinutes(15);
        jdbc.update("INSERT INTO discovery_source (source, listed_at) VALUES (?, now() - interval '1 day')", source);

        assertThat(catalogStore.reconcileSources(configured, grace, true)).isPresent();
        assertThat(jdbc.queryForObject("SELECT missing_since = now() FROM discovery_source WHERE source = ?",
                Boolean.class, source)).isTrue();
        jdbc.update("UPDATE discovery_source SET missing_since = now() - interval '1 hour' WHERE source = ?", source);
        assertThat(catalogStore.needsReconciliation(grace, catalog.repositoryIds())).isTrue();
        var restored = jdbc.queryForList("SELECT source FROM discovery_source", String.class);
        assertThat(catalogStore.reconcileSources(restored, grace, false)).isEmpty();
        assertThat(catalogStore.reconcileSources(configured, grace, true)).isPresent();

        jdbc.update("UPDATE discovery_source SET missing_since = now() - interval '16 minutes' WHERE source = ?", source);
        assertThat(catalogStore.reconcileSources(configured, grace, true)).isEmpty();
        assertThat(jdbc.queryForList("SELECT source FROM discovery_source WHERE source = ?", String.class, source)).isEmpty();
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void aJobFinishedByAStaleReplicaIsDiscoveredAndRemovedAfterGrace() {
        var repository = new Repository("retired", "https://example.org/retired", null, null, null, null, "apps");
        var id = repository.id();
        var grace = Duration.ofHours(24);
        queue.submit(List.of(repository), false, "schedule");
        var claim = queue.claim("old-replica", Duration.ofMinutes(5), List.of(id)).orElseThrow();
        var revision = store.createRevision(id, "main", "abc", "chunking", "selection", 1);
        store.publish(id, revision, 0, 0, 0, Map.of());
        assertThat(queue.finish(claim)).isPresent();

        assertThat(catalogStore.needsReconciliation(grace, catalog.repositoryIds())).isTrue();
        catalog.discover();
        assertThat(store.indexedRepositoryIds()).contains(id);
        assertThat(catalogStore.needsReconciliation(grace, catalog.repositoryIds())).isFalse();

        jdbc.update("UPDATE missing_repository SET missing_since = now() - interval '25 hours' WHERE repository_id = ?", id);
        assertThat(catalogStore.needsReconciliation(grace, catalog.repositoryIds())).isTrue();
        catalog.discover();
        assertThat(store.indexedRepositoryIds()).doesNotContain(id);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void clearingConfirmedRepositoriesLeavesOtherDeadlinesIntact() {
        var grace = Duration.ofMinutes(15);
        jdbc.update("DELETE FROM missing_repository");
        jdbc.update("UPDATE discovery_source SET missing_since = NULL");
        jdbc.update("""
                INSERT INTO missing_repository (repository_id, missing_since)
                VALUES ('returned', now() - interval '1 hour'), ('recent', now())
                """);
        assertThat(catalogStore.needsReconciliation(grace, catalog.repositoryIds())).isTrue();
        catalogStore.clearMissing(List.of("returned"));
        assertThat(catalogStore.needsReconciliation(grace, catalog.repositoryIds())).isFalse();
        assertThat(jdbc.queryForList("SELECT repository_id FROM missing_repository", String.class))
                .containsExactly("recent");
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void aNameListedTwice_isSavedAndReportedOnce_asEveryReplicaReadsIt() {
        String source = "github:paged";
        var first = new RepositoryDiscovery.DiscoveredRepository("svc", "https://example.org/svc", "main", false, false);
        var again = new RepositoryDiscovery.DiscoveredRepository("svc", "https://example.org/other", "dev", true, false);
        var other = new RepositoryDiscovery.DiscoveredRepository("lib", "https://example.org/lib", "main", false, false);
        var unavailable = new RepositoryDiscovery.Unavailable("big", "too large");

        CatalogStore.Listing saved = catalogStore.saveListing(source, new RepositoryDiscovery.Found(
                List.of(first, other, again), List.of(unavailable, new RepositoryDiscovery.Unavailable("big", "again"),
                        new RepositoryDiscovery.Unavailable("svc", "offline on another page"))));

        assertThat(saved.repositories()).containsExactly(other, first);
        assertThat(saved.unavailable()).containsExactly(unavailable);
        assertThat(catalogStore.listings(List.of(source))).containsEntry(source, saved);
    }

    @Test
    void discoveredRepositories_areKnown_afterTheConfiguredOnes_withTheirSource() {
        assertThat(catalog.repositoryIds()).startsWith(Fixtures.APP)
                .endsWith(EMPTY, SERVICE, REMOVABLE, DiscoveryFixtures.LEDGER);
        KnownRepository service = catalog.repository(SERVICE).orElseThrow();
        assertThat(service.source()).isEqualTo(GitHubStub.SOURCE);
        assertThat(service.repository().uri()).isEqualTo(DiscoveryFixtures.SERVICE_REPOSITORY.uri());
        assertThat(service.repository().branch()).isEqualTo("main");
        // the listed repository named like a configured one does not replace it
        assertThat(catalog.repository(Fixtures.DOCS).orElseThrow().source()).isEqualTo(RepositoryCatalog.CONFIGURED);
        assertThat(meterRegistry.get("jeap.context.discovery").tags("source", GitHubStub.SOURCE, "outcome",
                "SUCCEEDED").timer().count()).isPositive();
        assertThat(meterRegistry.get("jeap.context.discovery.repositories").tags("source", GitHubStub.SOURCE)
                .gauge().value()).isEqualTo(3);
    }

    @Test
    void aDiscoveredRepository_isIndexedAndSearched_likeAConfiguredOne() {
        assertThat(indexingService.index(catalog.repository(SERVICE).orElseThrow().repository(), false))
                .isIn(IndexingService.Outcome.INDEXED, IndexingService.Outcome.UP_TO_DATE);

        assertThat(searchService.search("humidity readings of the greenhouse sensors",
                new SearchFilters(List.of(SERVICE), null, null, null, null), 3))
                .first().satisfies(hit -> {
                    assertThat(hit.repositoryId()).isEqualTo(SERVICE);
                    assertThat(hit.path()).isEqualTo("README.md");
                });
    }

    @Test
    void anEmptyRepository_endsWithNothingToIndex_withoutFailure() throws Exception {
        assertThat(indexingService.index(catalog.repository(EMPTY).orElseThrow().repository(), false))
                .isEqualTo(IndexingService.Outcome.EMPTY);

        RepositoryStatus status = store.status(List.of(EMPTY)).get(EMPTY);
        assertThat(status.lastRunOutcome()).isEqualTo("EMPTY");
        assertThat(status.lastError()).isNull();
        assertThat(status.runState()).isEqualTo("IDLE");
        assertThat(status.activeRevision()).isNull();
        mockMvc.perform(get("/api/repositories/" + EMPTY)
                        .header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_READ)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value(GitHubStub.SOURCE))
                .andExpect(jsonPath("$.status.lastRunOutcome").value("EMPTY"))
                .andExpect(jsonPath("$.status.running").value(false));
    }

    @Test
    void theSources_reportWhatTheListingFound_andWhatWasLeftOut() throws Exception {
        mockMvc.perform(get("/api/sources").header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_READ)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].source").value(GitHubStub.SOURCE))
                .andExpect(jsonPath("$[0].kind").value("github"))
                .andExpect(jsonPath("$[0].name").value(GitHubStub.ORGANISATION))
                .andExpect(jsonPath("$[0].lastOutcome").value("SUCCEEDED"))
                .andExpect(jsonPath("$[0].listedAt").isNotEmpty())
                .andExpect(jsonPath("$[0].found").value(7))
                .andExpect(jsonPath("$[0].included").value(3))
                .andExpect(jsonPath("$[0].excludedByPattern").value(1))
                .andExpect(jsonPath("$[0].archived").value(1))
                .andExpect(jsonPath("$[0].forks").value(1))
                .andExpect(jsonPath("$[0].skipped[0].name").value(DiscoveryFixtures.CONFIGURED_NAME))
                .andExpect(jsonPath("$[0].skipped[0].id").value(Fixtures.DOCS))
                .andExpect(jsonPath("$[0].skipped[0].reason").value("the id is taken by a configured repository"));
    }

    @Test
    void discoveryOnDemand_needsTheIndexRole() throws Exception {
        mockMvc.perform(post("/api/sources/discovery").header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_READ)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/sources").header(HttpHeaders.AUTHORIZATION, bearer(CONTENT_READ)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/sources/discovery").header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_INDEX)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].included").value(3));
    }

    @Test
    void theApiAndTheTools_knowDiscoveredRepositories_andRejectUnknownIds() throws Exception {
        indexingService.index(catalog.repository(SERVICE).orElseThrow().repository(), false);

        mockMvc.perform(get("/api/repositories").header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_READ)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].source").value(RepositoryCatalog.CONFIGURED))
                .andExpect(jsonPath("$[?(@.id == '%s')].source".formatted(SERVICE)).value(GitHubStub.SOURCE))
                .andExpect(jsonPath("$[*].id").value(not(hasItem("fixture-greenhouse-infra-config"))));
        mockMvc.perform(get("/api/repositories/fixture-greenhouse-infra-config")
                        .header(HttpHeaders.AUTHORIZATION, bearer(REPOSITORIES_READ)))
                .andExpect(status().isNotFound());
        try (McpTestClient client = McpTestClient.connect("http://localhost:" + PORT, "/mcp",
                tokens.withRoles(CONTENT_READ))) {
            McpTestClient.ToolResult statistics = client.call("get_statistics", Map.of("repository", SERVICE));
            assertThat(statistics.isError()).isFalse();
            assertThat(statistics.text()).contains("\"repository\":\"" + SERVICE + "\"")
                    .contains("\"source\":\"" + GitHubStub.SOURCE + "\"").contains("\"indexed\":true");

            McpTestClient.ToolResult read = client.call("read_file", Map.of("repository", SERVICE,
                    "filePath", "README.md"));
            assertThat(read.isError()).isFalse();
            assertThat(read.text()).contains("Greenhouse telemetry");

            McpTestClient.ToolResult unknown = client.call("find_definition", Map.of("repository",
                    "fixture-old-greenhouse", "symbolName", "HiveScale"));
            assertThat(unknown.isError()).isTrue();
            assertThat(unknown.errorCode()).isEqualTo("REPOSITORY_NOT_FOUND");
        }
    }

    @Test
    void aRepositoryGoneFromTheListing_isRemovedFromTheIndex_onlyAfterTheGracePeriod() {
        // a configured repository indexed alongside, which the removal must leave alone
        indexingService.index(catalog.repository(Fixtures.APP).orElseThrow().repository(), false);
        assertThat(indexingService.index(catalog.repository(REMOVABLE).orElseThrow().repository(), true))
                .isEqualTo(IndexingService.Outcome.INDEXED);
        double removedBefore = removedCount();

        GitHubStub.remove(DiscoveryFixtures.REMOVABLE_NAME);
        List<SourceReport> reports = catalog.discover();

        assertThat(reports.getFirst().included()).isEqualTo(2);
        assertThat(catalog.isKnown(REMOVABLE)).isFalse();
        // still indexed, within the grace period (24 hours in this fixture)
        assertThat(rows("repository_state")).isEqualTo(1);
        assertThat(rows("chunk")).isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM missing_repository WHERE repository_id = ?",
                Integer.class, REMOVABLE)).isEqualTo(1);

        catalog.discover();
        assertThat(rows("chunk")).isPositive();

        jdbc.update("UPDATE missing_repository SET missing_since = missing_since - interval '25 hours' "
                + "WHERE repository_id = ?", REMOVABLE);
        catalog.discover();

        assertThat(rows("repository_state")).isZero();
        assertThat(rows("index_revision")).isZero();
        assertThat(rows("chunk")).isZero();
        assertThat(rows("symbol")).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM indexed_file f JOIN index_revision r ON r.id = f.revision_id
                WHERE r.repository_id = ?""", Integer.class, REMOVABLE)).isZero();
        assertThat(removedCount()).isEqualTo(removedBefore + 1);
        assertThat(store.indexedRepositoryIds()).doesNotContain(REMOVABLE).contains(Fixtures.APP);

        catalog.discover();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM missing_repository WHERE repository_id = ?",
                Integer.class, REMOVABLE)).as("forgotten once removed").isZero();
    }

    @Test
    void aFailedDiscovery_keepsTheListedRepositories_andRemovesNothing() {
        indexingService.index(catalog.repository(REMOVABLE).orElseThrow().repository(), false);
        GitHubStub.remove(DiscoveryFixtures.REMOVABLE_NAME);
        catalog.discover();
        jdbc.update("UPDATE missing_repository SET missing_since = missing_since - interval '25 hours' "
                + "WHERE repository_id = ?", REMOVABLE);

        GitHubStub.reset();
        GitHubStub.failWith(502);
        List<SourceReport> reports = catalog.discover();

        assertThat(reports.getFirst().lastOutcome()).isEqualTo("FAILED");
        assertThat(reports.getFirst().lastError()).contains("502");
        // the last successful listing - without the removable repository - stays in use
        assertThat(catalog.repositoryIds()).contains(SERVICE, EMPTY).doesNotContain(REMOVABLE);
        assertThat(rows("chunk")).as("nothing removed after a failed discovery").isPositive();
        assertThat(rows("repository_state")).isEqualTo(1);
    }

    private int rows(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM %s WHERE repository_id = ?".formatted(table), Integer.class,
                REMOVABLE);
    }

    private double removedCount() {
        Counter counter = meterRegistry.find("jeap.context.repositories.removed").counter();
        return counter == null ? 0 : counter.count();
    }
}
