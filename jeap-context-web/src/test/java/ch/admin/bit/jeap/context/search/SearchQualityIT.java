package ch.admin.bit.jeap.context.search;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.indexing.IndexingService;
import ch.admin.bit.jeap.context.domain.ingest.IdentifierTerms;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.NamedFiles;
import ch.admin.bit.jeap.context.domain.port.SearchFilters;
import ch.admin.bit.jeap.context.domain.port.SearchHit;
import ch.admin.bit.jeap.context.domain.search.HybridSearchService;
import ch.admin.bit.jeap.context.domain.search.TermStatistics;
import ch.admin.bit.jeap.context.testsupport.Fixtures;
import ch.admin.bit.jeap.context.testsupport.IndexingIntegrationTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * How well search answers the kinds of queries that went wrong on real jEAP repositories: a question naming the
 * product, names in any spelling, configuration keys, file names and paths.
 */
class SearchQualityIT extends IndexingIntegrationTestBase {

    private static final String CLASS = "src/main/java/ch/admin/bit/jeap/crypto/KeyReferenceCryptoService.java";
    private static final String TX_DOC = "docs/jeap-spring-boot-tx.md";

    @Autowired
    private IndexingService indexingService;
    @Autowired
    private IndexingProperties properties;
    @Autowired
    private HybridSearchService searchService;
    @Autowired
    private ChunkRetrieval retrieval;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TermStatistics termStatistics;

    @BeforeEach
    void indexFixtures() {
        indexingService.index(properties.repository(Fixtures.SEARCH).orElseThrow(), false);
        indexingService.index(properties.repository(Fixtures.APP).orElseThrow(), false);
        // counted after a publish in the background; counted now, so that every test sees the same counts
        termStatistics.refresh();
    }

    @Test
    void questionNamingTheProduct_ranksTheDocumentation_notWhatHasTheNameInItsPath() {
        // "jEAP" is a word, not an identifier: the files with jeap in their path or all over their content are no
        // longer boosted as if the query named them
        assertThat(IdentifierTerms.identifiers("How do I configure the transactional outbox in jEAP?")).isEmpty();
        List<String> paths = paths("How do I configure the transactional outbox in jEAP?", 3);

        assertThat(paths.getFirst()).isEqualTo("docs/outbox.md");
        // not indexed at all: SVGs are not on the include list
        assertThat(jdbc.queryForObject("SELECT count(*) FROM chunk WHERE path LIKE '%.svg'", Integer.class)).isZero();
    }

    @Test
    void className_ranksTheClassFirst_inAnySpelling() {
        assertThat(paths("KeyReferenceCryptoService", 5).getFirst()).isEqualTo(CLASS);
        assertThat(paths("key_reference_crypto_service", 5).getFirst()).isEqualTo(CLASS);
        assertThat(paths("KeyReferenceCryptoService.java", 5).getFirst()).isEqualTo(CLASS);
    }

    @Test
    void classNameInLowerCase_ranksTheClassFirst_asTheWholeQuery_orAsALongWordInAQuestion() {
        // one word without a case boundary is no identifier, but it equals the canonical form of the file's name
        assertThat(paths("keyreferencecryptoservice", 5).getFirst()).isEqualTo(CLASS);
        assertThat(paths("where is keyreferencecryptoservice used", 5).getFirst()).isEqualTo(CLASS);
    }

    @Test
    void aFileStemWord_matchesTheWholeFileName_notItsStart() {
        List<SearchHit> hits = retrieval.exactIdentifiers(
                new NamedFiles(Set.of(), Set.of("keyreference"), Set.of(), Set.of()),
                filters(List.of(Fixtures.SEARCH), null), 20).all();

        assertThat(hits).isEmpty();
    }

    @Test
    void snakeCaseName_inAFileNamedOtherwise_ranksTheChunkMentioningIt_aboveChunksRepeatingItsParts() {
        assertThat(paths("SPRING_PROFILES_ACTIVE", 3)).contains("service/README.md");
    }

    @Test
    void chunksMentioningAnIdentifier_followTheFilesNamedAfterIt_withinTheLimit_andTheFilters() {
        NamedFiles crypto = new NamedFiles(Set.of("keyreferencecryptoservice"), Set.of(), Set.of(), Set.of());

        ChunkRetrieval.ExactMatches matches = retrieval.exactIdentifiers(crypto, filters(List.of(Fixtures.SEARCH), null),
                20);
        assertThat(matches.named()).extracting(SearchHit::path).containsOnly(CLASS);
        assertThat(matches.mentioning()).extracting(SearchHit::path).containsExactly("docs/crypto.md");
        assertThat(matches.all().getFirst().path()).isEqualTo(CLASS);

        // the named file comes first, and the mentions do not add to the limit
        ChunkRetrieval.ExactMatches one = retrieval.exactIdentifiers(crypto, filters(List.of(Fixtures.SEARCH), null), 1);
        assertThat(one.all()).extracting(SearchHit::path).containsExactly(CLASS);

        // restricted by the same filters as every retrieval path
        assertThat(retrieval.exactIdentifiers(crypto, filters(List.of(Fixtures.SEARCH), "docs/"), 20).named()).isEmpty();
        assertThat(retrieval.exactIdentifiers(crypto, filters(List.of(Fixtures.SEARCH), "docs/"), 20).mentioning())
                .extracting(SearchHit::path).containsExactly("docs/crypto.md");
        assertThat(retrieval.exactIdentifiers(crypto, filters(List.of(Fixtures.APP), null), 20).all()).isEmpty();
        assertThat(retrieval.exactIdentifiers(
                new NamedFiles(Set.of("springprofilesactive"), Set.of(), Set.of(), Set.of()),
                filters(List.of(Fixtures.SEARCH), "src/"), 20).all()).isEmpty();
    }

    @Test
    void kebabCaseName_findsTheFileNamedAfterIt() {
        assertThat(paths("jeap-spring-boot-tx", 5).getFirst()).isEqualTo(TX_DOC);
    }

    @Test
    void snakeCaseName_findsTheFileThatSetsIt() {
        assertThat(paths("JAVA_TOOL_OPTIONS", 5).getFirst()).isEqualTo("Dockerfile");
    }

    @Test
    void configurationKey_andPartOfIt_findTheDocumentation() {
        // the stylesheet is full of "jeap", one of the words of the key: without a ranking that weighs rare terms,
        // it competes with the documentation - by default stylesheets are not indexed at all
        assertThat(paths("jeap.datasource.aws.failover-retry.enabled", 3)).contains(TX_DOC);
        assertThat(paths("failover-retry", 5).getFirst()).isEqualTo(TX_DOC);
    }

    @Test
    void path_findsTheFilesWhosePathEndsWithIt_beforeOthersOfTheSameName() {
        List<String> paths = paths("src/main/resources/application.yml", 5);

        assertThat(paths.getFirst()).isEqualTo("service/src/main/resources/application.yml");
        assertThat(paths.indexOf("config/application.yml")).isNotZero();
    }

    @Test
    void pathSuffix_matchesAtADirectoryBoundary_andTheWholePath() {
        List<SearchHit> hits = retrieval.exactIdentifiers(
                new NamedFiles(Set.of(), Set.of(), Set.of(), Set.of("src/main/resources/application.yml")),
                filters(List.of(Fixtures.SEARCH, Fixtures.APP), null), 20).all();

        assertThat(hits).extracting(hit -> hit.repositoryId() + ":" + hit.path()).containsExactlyInAnyOrder(
                Fixtures.SEARCH + ":service/src/main/resources/application.yml",
                Fixtures.APP + ":src/main/resources/application.yml");
    }

    @Test
    void likeWildcardsInAPath_areLiteral() {
        List<SearchHit> hits = retrieval.exactIdentifiers(
                new NamedFiles(Set.of(), Set.of(), Set.of(), Set.of("my_dir/settings.yml")),
                filters(List.of(Fixtures.SEARCH), null), 20).all();

        assertThat(hits).extracting(SearchHit::path).containsExactly("config/my_dir/settings.yml");
    }

    @Test
    void whatIsNotANameOrPath_isRejected_beforeItReachesTheDatabase() {
        SearchFilters filters = filters(List.of(Fixtures.SEARCH), null);
        assertThatThrownBy(() -> retrieval.exactIdentifiers(
                new NamedFiles(Set.of(), Set.of(), Set.of(), Set.of("%/settings.yml")), filters, 20))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> retrieval.exactIdentifiers(
                new NamedFiles(Set.of(), Set.of(), Set.of("settings.yml' OR '1'='1"), Set.of()), filters, 20))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> retrieval.exactIdentifiers(
                new NamedFiles(Set.of("a | b"), Set.of(), Set.of(), Set.of()), filters, 20))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> retrieval.exactIdentifiers(
                new NamedFiles(Set.of(), Set.of("a:*"), Set.of(), Set.of()), filters, 20))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void namedFiles_areRestrictedByTheFilters_likeEveryOtherRetrievalPath() {
        NamedFiles applicationYml = new NamedFiles(Set.of(), Set.of(), Set.of("application.yml"),
                Set.of("src/main/resources/application.yml"));

        assertThat(retrieval.exactIdentifiers(applicationYml, filters(List.of(Fixtures.APP), null), 20).all())
                .isNotEmpty().allSatisfy(hit -> assertThat(hit.repositoryId()).isEqualTo(Fixtures.APP));
        assertThat(retrieval.exactIdentifiers(applicationYml, filters(List.of(Fixtures.SEARCH), "config/"), 20).all())
                .extracting(SearchHit::path).containsExactly("config/application.yml");
        assertThat(retrieval.exactIdentifiers(new NamedFiles(Set.of(), Set.of("keyreferencecryptoservice"), Set.of(),
                Set.of()), filters(List.of(Fixtures.SEARCH), "docs/"), 20).all()).isEmpty();
    }

    @Test
    void fileNameColumns_matchTheCanonicalFormComputedInJava() {
        List<String> mismatches = jdbc.query("SELECT DISTINCT path, file_name, file_stem FROM chunk",
                (rs, row) -> {
                    String path = rs.getString(1);
                    String expectedName = path.substring(path.lastIndexOf('/') + 1).toLowerCase(java.util.Locale.ROOT);
                    boolean matches = expectedName.equals(rs.getString(2))
                            && IdentifierTerms.fileStem(path).equals(rs.getString(3));
                    return matches ? null : path + " -> " + rs.getString(2) + ", " + rs.getString(3);
                }).stream().filter(java.util.Objects::nonNull).toList();

        assertThat(mismatches).isEmpty();
    }

    private List<String> paths(String query, int limit) {
        return searchService.search(query, filters(List.of(Fixtures.SEARCH), null), limit).stream()
                .map(SearchHit::path).distinct().toList();
    }

    private static SearchFilters filters(List<String> repositories, String pathPrefix) {
        return new SearchFilters(repositories, pathPrefix, null, null, null);
    }
}
