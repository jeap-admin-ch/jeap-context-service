package ch.admin.bit.jeap.context.domain.search;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.catalog.RepositoryCatalog;
import ch.admin.bit.jeap.context.domain.indexing.EmbeddingIdentity;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.ExactMatches;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval.TermFrequencies;
import ch.admin.bit.jeap.context.domain.port.IndexingMetrics;
import ch.admin.bit.jeap.context.domain.port.SearchFilters;
import ch.admin.bit.jeap.context.domain.port.SearchHit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.notNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Which result lists leave out test code, and what a search tells about the test code it left out.
 */
class HybridSearchServiceTest {

    private static final SearchFilters ALL = new SearchFilters(List.of("repo"), null, null, null, null);

    private final ChunkRetrieval retrieval = mock(ChunkRetrieval.class);
    private final IndexingMetrics metrics = mock(IndexingMetrics.class);
    private HybridSearchService service;

    @BeforeEach
    void setUp() {
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        when(embeddingModel.embed(anyString())).thenReturn(new float[]{1f});
        when(retrieval.termFrequencies(any())).thenReturn(TermFrequencies.UNKNOWN);
        when(retrieval.exactIdentifiers(any(), any(), anyInt())).thenReturn(ExactMatches.NONE);
        IndexingProperties properties = properties();
        service = new HybridSearchService(retrieval, embeddingModel, metrics, properties,
                new RepositoryCatalog(properties, null, null, null, null));
    }

    @Test
    void aQuestionNotAboutTesting_leavesTestCodeOutOfEveryList_andTellsWhatMatched() {
        when(retrieval.lexical(any(), argThat(filters -> "test".equals(filters.contentKind())), anyInt()))
                .thenReturn(List.of(hit("src/test/java/TemplateRepositoryTest.java", 0),
                        hit("src/test/java/TemplateRepositoryTest.java", 1),
                        hit("src/test/java/TemplateParserTest.java", 0)));
        when(retrieval.exactIdentifiers(any(), argThat(filters -> "test".equals(filters.contentKind())), anyInt()))
                .thenReturn(new ExactMatches(List.of(hit("src/test/java/ProcessTemplateTest.java", 0)), List.of()));

        HybridSearchService.Results results = service.search("What is a ProcessTemplate?", ALL, false, 5);

        SearchFilters withoutTests = ALL.excludingTests();
        verify(retrieval).semantic(any(), eq(withoutTests), anyInt());
        verify(retrieval).lexical(any(), eq(withoutTests), anyInt());
        verify(retrieval).exactIdentifiers(any(), eq(withoutTests), anyInt());
        // the hint: the keyword search and the exact match over test code, within the same filters
        verify(retrieval).lexical(any(), eq(ALL.onlyTests()), eq(HybridSearchService.MAX_TEST_CHUNKS));
        verify(retrieval).exactIdentifiers(any(), eq(ALL.onlyTests()), eq(HybridSearchService.MAX_TEST_CHUNKS));
        verify(retrieval, never()).semantic(any(), eq(ALL.onlyTests()), anyInt());
        assertThat(results.testsLeftOut().chunks()).isEqualTo(4);
        assertThat(results.testsLeftOut().files()).extracting(HybridSearchService.TestFile::path)
                .hasSize(HybridSearchService.MAX_TEST_FILES)
                .startsWith("src/test/java/ProcessTemplateTest.java")
                .doesNotHaveDuplicates();
        verify(metrics).searchCompleted(any(), any(), any(), notNull(), anyInt());
    }

    @Test
    void aQuestionAboutTesting_searchesTestCode_withoutAHint() {
        HybridSearchService.Results results = service.search("How do I test the ProcessTemplate?", ALL, false, 5);

        assertSearchedOnceWith(ALL);
        assertThat(results.testsLeftOut()).isNull();
        verify(metrics).searchCompleted(any(), any(), any(), isNull(), anyInt());
    }

    @Test
    void testCodeAskedFor_isSearched_withoutAHint() {
        HybridSearchService.Results results = service.search("What is a ProcessTemplate?", ALL, true, 5);

        assertSearchedOnceWith(ALL);
        assertThat(results.testsLeftOut()).isNull();
    }

    @Test
    void aContentKindAskedFor_decidesAlone() {
        SearchFilters tests = ALL.onlyTests();
        assertThat(service.search("What is a ProcessTemplate?", tests, false, 5).testsLeftOut()).isNull();
        assertSearchedOnceWith(tests);

        SearchFilters documentation = new SearchFilters(List.of("repo"), null, null, null, "documentation");
        assertThat(service.search("What is a ProcessTemplate?", documentation, false, 5).testsLeftOut()).isNull();
        verify(retrieval).semantic(any(), eq(documentation), anyInt());
    }

    @Test
    void theHint_keepsTheOtherFilters() {
        SearchFilters main = new SearchFilters(List.of("repo"), "inbox/", "java", "java", null);

        service.search("sequential inbox", main, false, 5);

        ArgumentCaptor<SearchFilters> filters = ArgumentCaptor.forClass(SearchFilters.class);
        verify(retrieval, atLeastOnce()).lexical(any(), filters.capture(), anyInt());
        assertThat(filters.getAllValues()).containsExactlyInAnyOrder(main.excludingTests(),
                new SearchFilters(List.of("repo"), "inbox/", "java", "java", "test", false));
    }

    private void assertSearchedOnceWith(SearchFilters filters) {
        verify(retrieval).semantic(any(), eq(filters), anyInt());
        verify(retrieval).lexical(any(), eq(filters), anyInt());
        verify(retrieval).exactIdentifiers(any(), eq(filters), anyInt());
        verify(retrieval).lexical(any(), any(), anyInt());
        verify(retrieval).exactIdentifiers(any(), any(), anyInt());
    }

    @Test
    void theQuery_isEmbeddedInTheFormTheModelExpects() {
        PrefixingModel model = mock(PrefixingModel.class);
        when(model.query(anyString())).thenAnswer(invocation -> "query: " + invocation.getArgument(0));
        when(model.embed(anyString())).thenReturn(new float[]{1f});
        IndexingProperties properties = properties();
        HybridSearchService prefixed = new HybridSearchService(retrieval, model, metrics, properties,
                new RepositoryCatalog(properties, null, null, null, null));

        prefixed.search("Wie werden Gebühren berechnet?", ALL, 5);

        verify(model).embed("query: Wie werden Gebühren berechnet?");
        verify(model, never()).passage(anyString());
    }

    @Test
    void aWordNoChunkContains_isEmbeddedCorrected_byAModelOfOneLanguage_andAsWritten_byAMultilingualOne() {
        assertThat(embeddedWithLanguages(List.of("en"))).isEqualTo("Wann endet die first?");
        assertThat(embeddedWithLanguages(List.of("en", "de"))).isEqualTo("Wann endet die Frist?");
    }

    /** The text a model of these languages embeds for a German question whose Frist no chunk contains. */
    private String embeddedWithLanguages(List<String> languages) {
        PrefixingModel model = mock(PrefixingModel.class);
        when(model.languages()).thenReturn(languages);
        when(model.query(anyString())).thenAnswer(invocation -> invocation.getArgument(0));
        when(model.embed(anyString())).thenReturn(new float[]{1f});
        ChunkRetrieval english = mock(ChunkRetrieval.class);
        when(english.termFrequencies(any())).thenReturn(new TermFrequencies(100, Map.of("first", 5)));
        when(english.similarTerms(any(), anyInt(), anyInt())).thenReturn(new ChunkRetrieval.SimilarTerms(true,
                Map.of("frist", List.of(new ChunkRetrieval.SimilarTerm("first", 5, 0.5))), Map.of("frist", 0)));
        when(english.exactIdentifiers(any(), any(), anyInt())).thenReturn(ExactMatches.NONE);
        IndexingProperties properties = new Binder(new MapConfigurationPropertySource(Map.of(
                "jeap.context.repositories[0].id", "repo",
                "jeap.context.repositories[0].uri", "https://example.org/repo.git")))
                .bindOrCreate("jeap.context", IndexingProperties.class);
        new HybridSearchService(english, model, metrics, properties,
                new RepositoryCatalog(properties, null, null, null, null)).search("Wann endet die Frist?", ALL, 5);

        // the keyword search gets the correction whatever the model
        verify(english, atLeastOnce()).lexical(argThat(terms -> terms.contains("first") && !terms.contains("frist")), any(),
                anyInt());
        ArgumentCaptor<String> embedded = ArgumentCaptor.forClass(String.class);
        verify(model).embed(embedded.capture());
        return embedded.getValue();
    }

    /** A model that says how it expects its inputs. */
    private interface PrefixingModel extends EmbeddingModel, EmbeddingIdentity {
    }

    private static SearchHit hit(String path, int index) {
        return new SearchHit(UUID.nameUUIDFromBytes((path + index).getBytes(StandardCharsets.UTF_8)), "repo", "c0ffee", path, index * 10 + 1,
                index * 10 + 10, "java", "java", "test", "treesitter-java", null, null, "content of " + path + index,
                1.0, null, 1.0);
    }

    private static IndexingProperties properties() {
        return new Binder(new MapConfigurationPropertySource(Map.of(
                "jeap.context.repositories[0].id", "repo",
                "jeap.context.repositories[0].uri", "https://example.org/repo.git",
                "jeap.context.search.typo-tolerance", "false")))
                .bindOrCreate("jeap.context", IndexingProperties.class);
    }
}
