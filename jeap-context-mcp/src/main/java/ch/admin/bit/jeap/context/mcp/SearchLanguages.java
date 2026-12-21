package ch.admin.bit.jeap.context.mcp;

import ch.admin.bit.jeap.context.domain.indexing.EmbeddingIdentity;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;

import java.util.List;
import java.util.Locale;

/**
 * Names the languages the search understands in the descriptions of the tools: they are those of the embedding model
 * an instance configures ({@link EmbeddingIdentity#languages()}), so a description says {@value #PLACEHOLDER} where
 * they go, and this fills it in when the tools are registered. The keyword search is the same for every model: it
 * matches the words of the query as they are written in the content, in the content's language - nothing is
 * translated.
 */
final class SearchLanguages implements BeanPostProcessor {

    /** Where a tool description names the languages. */
    static final String PLACEHOLDER = "{search-languages}";

    private final ObjectProvider<EmbeddingModel> embeddingModel;

    SearchLanguages(ObjectProvider<EmbeddingModel> embeddingModel) {
        this.embeddingModel = embeddingModel;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (!(bean instanceof List<?> list) || list.isEmpty()
                || !list.stream().allMatch(SyncToolSpecification.class::isInstance)) {
            return bean;
        }
        String sentence = sentence(EmbeddingIdentity.of(embeddingModel.getObject()).languages());
        return list.stream()
                .map(SyncToolSpecification.class::cast)
                .map(specification -> withLanguages(specification, sentence))
                .toList();
    }

    private static SyncToolSpecification withLanguages(SyncToolSpecification specification, String sentence) {
        McpSchema.Tool tool = specification.tool();
        if (tool.description() == null || !tool.description().contains(PLACEHOLDER)) {
            return specification;
        }
        McpSchema.Tool described = new McpSchema.Tool(tool.name(), tool.title(),
                tool.description().replace(PLACEHOLDER, sentence), tool.inputSchema(), tool.outputSchema(),
                tool.annotations(), tool.meta(), tool.icons());
        return new SyncToolSpecification(described, specification.callHandler());
    }

    /** What the description says about the languages, given as ISO 639 codes. */
    static String sentence(List<String> languages) {
        String keywords = "The keyword search matches words as they are written in the content.";
        if (languages.isEmpty()) {
            return "Ask in the language of the indexed content for the best results. " + keywords;
        }
        List<String> names = languages.stream()
                .map(code -> Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH))
                .toList();
        if (names.size() == 1) {
            return "The semantic search understands %1$s only: ask in %1$s for the best results. %2$s"
                    .formatted(names.getFirst(), keywords);
        }
        String all = String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.getLast();
        return ("The semantic search understands %s: a question in any of them finds content in any of them, but "
                + "content in the language of the question ranks first - if the answer may be in another of them, "
                + "ask again in it. %s").formatted(all, keywords);
    }
}
