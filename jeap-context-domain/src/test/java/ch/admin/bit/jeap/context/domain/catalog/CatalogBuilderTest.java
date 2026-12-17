package ch.admin.bit.jeap.context.domain.catalog;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.port.CatalogStore;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.DiscoveredRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class CatalogBuilderTest {

    private static final IndexingProperties.Repository CONFIGURED_PORTAL = new IndexingProperties.Repository(
            "example-services-portal", "https://example.org/configured/shop-portal.git", "main", null, null, null, "default");

    @Test
    void configuredRepositoriesComeFirst_thenTheSourcesInTheirOrder_eachByName() {
        CatalogBuilder.Built built = CatalogBuilder.build(List.of(CONFIGURED_PORTAL),
                List.of(source("Example-Services"), source("Example-Orders-Input")),
                Map.of("github:Example-Services", listing(repository("stock"), repository("Archive")),
                        "github:Example-Orders-Input", listing(repository("api"))));

        assertThat(built.repositories()).extracting(KnownRepository::id)
                .containsExactly("example-services-portal", "example-services-archive", "example-services-stock", "example-orders-input-api");
        assertThat(built.repositories()).extracting(KnownRepository::source)
                .containsExactly("configured", "github:Example-Services", "github:Example-Services", "github:Example-Orders-Input");
    }

    @Test
    void aDiscoveredRepository_isIndexedLikeAConfiguredOne_withTheSettingsOfItsSource() {
        IndexingProperties.Source source = new IndexingProperties.Source("Example-Services", null, "sample-app", null, null,
                null, false, false, "shop-", List.of("**/*.xsd"), List.of("legacy/**"), "default");

        KnownRepository known = CatalogBuilder.build(List.of(), List.of(source),
                Map.of("github:Example-Services", listing(new DiscoveredRepository("Stock_List",
                        "https://github.com/Example-Services/Stock_List.git", "develop", false, false))))
                .repositories().getFirst();

        assertThat(known.repository()).isEqualTo(new IndexingProperties.Repository("shop-stock-list",
                "https://github.com/Example-Services/Stock_List.git", "develop", List.of("legacy/**"), "sample-app",
                List.of("**/*.xsd"), "default"));
        assertThat(known.source()).isEqualTo("github:Example-Services");
    }

    @Test
    void archivedRepositoriesAndForks_areLeftOutByDefault() {
        CatalogBuilder.Built built = CatalogBuilder.build(List.of(), List.of(source("Example-Services")),
                Map.of("github:Example-Services", listing(repository("portal"),
                        new DiscoveredRepository("old", "https://example.org/old.git", "main", true, false),
                        new DiscoveredRepository("copy", "https://example.org/copy.git", "main", false, true))));

        assertThat(built.repositories()).extracting(KnownRepository::id).containsExactly("example-services-portal");
        assertThat(built.counts().get("github:Example-Services")).satisfies(counts -> {
            assertThat(counts.found()).isEqualTo(3);
            assertThat(counts.included()).isEqualTo(1);
            assertThat(counts.archived()).isEqualTo(1);
            assertThat(counts.forks()).isEqualTo(1);
        });
    }

    @Test
    void archivedRepositoriesAndForks_areIndexedWhenTheSourceIncludesThem() {
        IndexingProperties.Source source = new IndexingProperties.Source("Example-Services", null, null, null, null, null,
                true, true, null, null, null, "default");

        CatalogBuilder.Built built = CatalogBuilder.build(List.of(), List.of(source), Map.of("github:Example-Services",
                listing(new DiscoveredRepository("old", "https://example.org/old.git", "main", true, false),
                        new DiscoveredRepository("copy", "https://example.org/copy.git", "main", false, true))));

        assertThat(built.repositories()).extracting(KnownRepository::id)
                .containsExactly("example-services-copy", "example-services-old");
    }

    @Test
    void repositoryPatterns_includeAndExclude_byGlobOverTheWholeName_ignoringCase() {
        IndexingProperties.Source source = new IndexingProperties.Source("Example-Services", null, null, null,
                List.of("shop-*", "stock-?"), List.of("*infra*", "*-{tmp,temp}"), false, false, "shop", null, null, "default");

        CatalogBuilder.Built built = CatalogBuilder.build(List.of(), List.of(source), Map.of("github:Example-Services",
                listing(repository("shop-portal"), repository("SHOP-Infra-Config"), repository("shop-portal-temp"),
                        repository("stock-a"), repository("stock-ab"), repository("other"))));

        assertThat(built.repositories()).extracting(KnownRepository::id).containsExactly("shop-shop-portal",
                "shop-stock-a");
        assertThat(built.counts().get("github:Example-Services").excludedByPattern()).isEqualTo(4);
    }

    @Test
    void aConfiguredRepository_winsOverADiscoveredOneWithTheSameId() {
        CatalogBuilder.Built built = CatalogBuilder.build(List.of(CONFIGURED_PORTAL), List.of(source("Example-Services")),
                Map.of("github:Example-Services", listing(repository("Portal"))));

        assertThat(built.repositories()).singleElement().satisfies(known -> {
            assertThat(known.source()).isEqualTo("configured");
            assertThat(known.repository().uri()).isEqualTo("https://example.org/configured/shop-portal.git");
        });
        assertThat(built.counts().get("github:Example-Services").skipped()).containsExactly(new SourceReport.Skipped(
                "Portal", "example-services-portal", "the id is taken by a configured repository"));
    }

    @Test
    void amongSourcesWithTheSamePrefix_theFirstInTheConfigurationWins() {
        CatalogBuilder.Built built = CatalogBuilder.build(List.of(),
                List.of(prefixed("Example-Frontend", "shop"), prefixed("Example-Services", "shop-")),
                Map.of("github:Example-Services", listing(repository("common-config")),
                        "github:Example-Frontend", listing(repository("common-config"))));

        assertThat(built.repositories()).singleElement().satisfies(known -> {
            assertThat(known.id()).isEqualTo("shop-common-config");
            assertThat(known.source()).isEqualTo("github:Example-Frontend");
        });
        assertThat(built.counts().get("github:Example-Services").skipped()).singleElement()
                .extracting(SourceReport.Skipped::reason)
                .isEqualTo("the id is taken by a repository of github:Example-Frontend");
    }

    @Test
    void anOrganisationAndAProjectOfTheSameName_collide_andTheFirstWins() {
        IndexingProperties.Source project = new IndexingProperties.Source(null, "JEAP", null,
                "https://bitbucket.example.org", null, null, false, false, null, null, null, "default");

        CatalogBuilder.Built built = CatalogBuilder.build(List.of(), List.of(source("jeap"), project),
                Map.of("github:jeap", listing(repository("jeap-messaging")),
                        "bitbucket:JEAP", listing(repository("jeap-messaging"), repository("jeap-legacy"))));

        assertThat(built.repositories()).extracting(KnownRepository::id, KnownRepository::source).containsExactly(
                tuple("jeap-jeap-messaging", "github:jeap"), tuple("jeap-jeap-legacy", "bitbucket:JEAP"));
        assertThat(built.counts().get("bitbucket:JEAP").skipped()).containsExactly(new SourceReport.Skipped(
                "jeap-messaging", "jeap-jeap-messaging", "the id is taken by a repository of github:jeap"));
    }

    @Test
    void namesOfOneSourceGivingTheSameId_keepTheFirstByName_whateverTheOrderOfTheListing() {
        for (List<DiscoveredRepository> order : List.of(
                List.of(repository("foo_bar"), repository("Foo-Bar")),
                List.of(repository("Foo-Bar"), repository("foo_bar")))) {
            CatalogBuilder.Built built = CatalogBuilder.build(List.of(), List.of(source("Example-Services")),
                    Map.of("github:Example-Services", new CatalogStore.Listing(Instant.EPOCH, order)));

            assertThat(built.repositories()).singleElement().extracting(known -> known.repository().uri())
                    .isEqualTo("https://example.org/Foo-Bar.git");
            assertThat(built.counts().get("github:Example-Services").skipped()).singleElement()
                    .extracting(SourceReport.Skipped::name).isEqualTo("foo_bar");
        }
    }

    @Test
    void theIdsOfSources_carryTheirNames_orTheirPrefixes() {
        CatalogBuilder.Built built = CatalogBuilder.build(List.of(),
                List.of(source("Example-Frontend"), prefixed("Example-Services", "shop-")),
                Map.of("github:Example-Services", listing(repository("common-config")),
                        "github:Example-Frontend", listing(repository("common-config"))));

        assertThat(built.repositories()).extracting(KnownRepository::id)
                .containsExactly("example-frontend-common-config", "shop-common-config");
    }

    @Test
    void aSourceWithoutListing_contributesNothing() {
        CatalogBuilder.Built built = CatalogBuilder.build(List.of(CONFIGURED_PORTAL), List.of(source("Example-Services")),
                Map.of());

        assertThat(built.repositories()).extracting(KnownRepository::id).containsExactly("example-services-portal");
        assertThat(built.counts()).isEmpty();
    }

    @Test
    void aRepositoryWhoseNameGivesNoId_isSkipped() {
        CatalogBuilder.Built built = CatalogBuilder.build(List.of(), List.of(source("Example-Services")),
                Map.of("github:Example-Services", listing(repository("___"))));

        assertThat(built.repositories()).isEmpty();
        assertThat(built.counts().get("github:Example-Services").skipped()).singleElement()
                .extracting(SourceReport.Skipped::reason).isEqualTo("its name gives no id");
    }

    private static IndexingProperties.Source source(String organisation) {
        return prefixed(organisation, null);
    }

    private static IndexingProperties.Source prefixed(String organisation, String idPrefix) {
        return new IndexingProperties.Source(organisation, null, null, null, null, null, false, false, idPrefix, null,
                null, "default");
    }

    private static DiscoveredRepository repository(String name) {
        return new DiscoveredRepository(name, "https://example.org/" + name + ".git", "main", false, false);
    }

    private static CatalogStore.Listing listing(DiscoveredRepository... repositories) {
        return new CatalogStore.Listing(Instant.EPOCH, List.of(repositories));
    }
}
