package ch.admin.bit.jeap.context.mcp;

import ch.admin.bit.jeap.context.domain.indexing.EmbeddingIdentity;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.list;

class SearchLanguagesTest {

    @Test
    void oneLanguage_isNamed_asTheOneToAskIn() {
        assertThat(SearchLanguages.sentence(List.of("en"))).isEqualTo("""
                The semantic search understands English only: ask in English for the best results. The keyword search \
                matches words as they are written in the content.""");
    }

    @Test
    void severalLanguages_areNamed_asUnderstoodAcrossEachOther_withAskingAgainInAnother() {
        assertThat(SearchLanguages.sentence(List.of("en", "de"))).isEqualTo("""
                The semantic search understands English and German: a question in any of them finds content in any \
                of them, but content in the language of the question ranks first - if the answer may be in another \
                of them, ask again in it. The keyword search matches words as they are written in the content.""");
        assertThat(SearchLanguages.sentence(List.of("de", "fr", "it"))).startsWith(
                "The semantic search understands German, French and Italian:");
    }

    @Test
    void unknownLanguages_askForTheLanguageOfTheContent() {
        assertThat(SearchLanguages.sentence(List.of()))
                .startsWith("Ask in the language of the indexed content for the best results.");
    }

    @Test
    void toolSpecifications_getTheLanguagesOfTheModel_whereTheirDescriptionNamesThem() {
        SyncToolSpecification search = specification("query_codebase", "Searches. {search-languages} Returns.");
        SyncToolSpecification read = specification("read_file", "Reads a file.");

        Object processed = new SearchLanguages(provider(new LanguageModel(List.of("en", "de"))))
                .postProcessAfterInitialization(List.of(search, read), "tools");

        assertThat(processed).asInstanceOf(list(SyncToolSpecification.class))
                .satisfiesExactly(
                        first -> {
                            assertThat(first.tool().description()).isEqualTo("Searches. "
                                    + SearchLanguages.sentence(List.of("en", "de")) + " Returns.");
                            assertThat(first.tool().name()).isEqualTo("query_codebase");
                            assertThat(first.tool().inputSchema()).isEqualTo(search.tool().inputSchema());
                            assertThat(first.callHandler()).isSameAs(search.callHandler());
                        },
                        second -> assertThat(second).isSameAs(read));
    }

    @Test
    void otherBeans_areLeftAsTheyAre() {
        List<String> names = List.of("a", "b");
        SearchLanguages languages = new SearchLanguages(provider(new LanguageModel(List.of("en"))));

        assertThat(languages.postProcessAfterInitialization(names, "names")).isSameAs(names);
        assertThat(languages.postProcessAfterInitialization(List.of(), "empty")).isEqualTo(List.of());
    }

    private static SyncToolSpecification specification(String name, String description) {
        McpSchema.Tool tool = new McpSchema.Tool(name, null, description, Map.of("type", "object"), null, null, null);
        return new SyncToolSpecification(tool, (context, request) -> null);
    }

    private static ObjectProvider<EmbeddingModel> provider(EmbeddingModel model) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("embeddingModel", model);
        return beans.getBeanProvider(EmbeddingModel.class);
    }

    private record LanguageModel(List<String> languages) implements EmbeddingModel, EmbeddingIdentity {

        @Override
        public String fingerprint() {
            return "test";
        }

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public float[] embed(Document document) {
            throw new UnsupportedOperationException();
        }
    }
}
