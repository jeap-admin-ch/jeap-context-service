package ch.admin.bit.jeap.context.embedding;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The local embedding model, below {@code jeap.context.embedding}: an ONNX sentence-transformer and its Hugging Face
 * tokenizer. The default is all-MiniLM-L6-v2 from the classpath - the artifact jeap-embedding-model-all-minilm-l6-v2,
 * a dependency of this module, so nothing is downloaded at runtime. Another model can be given as files
 * ({@code file:/models/...}, e.g. unpacked from its artifact into an image layer).
 *
 * @param modelUri        location of the ONNX model
 * @param tokenizerUri    location of {@code tokenizer.json}
 * @param modelSha256     the SHA-256 the model must have, if set; the startup fails on any other
 * @param tokenizerSha256 the SHA-256 the tokenizer must have, if set
 * @param dimensions      dimensions of the vectors the model produces; must match the model and the database schema
 * @param maxTokens       longer inputs are truncated by the tokenizer
 * @param threads         threads ONNX Runtime computes one batch with; all processors the JVM sees by default (in a
 *                        container its CPU limit, e.g. the vCPUs of an ECS task). ONNX Runtime's own default is one
 *                        per physical core, which leaves the hyperthreads of a vCPU idle
 * @param queryPrefix     put in front of a search query before it is embedded, for models trained with one
 *                        (multilingual-e5: {@code "query: "}); none by default
 * @param passagePrefix   put in front of every indexed chunk before it is embedded (multilingual-e5:
 *                        {@code "passage: "}); none by default. Part of the model's fingerprint: changing it embeds
 *                        every file again
 * @param languages       the languages the model understands, as two-letter ISO 639-1 codes; {@code en} for the
 *                        default model. Named in the descriptions of the search tools. With more than one, the
 *                        semantic search embeds the query as written, without the typo correction - list only
 *                        languages the model really understands
 * @param pooling         how the model makes one vector of its token embeddings, as it was trained (its
 *                        {@code 1_Pooling/config.json}): {@code mean} (the default, all-MiniLM-L6-v2, multilingual-e5)
 *                        or {@code cls} (granite-embedding). Part of the model's fingerprint
 */
@Validated
@ConfigurationProperties("jeap.context.embedding")
public record EmbeddingProperties(
        @DefaultValue("classpath:all-minilm-l6-v2/model.onnx") String modelUri,
        @DefaultValue("classpath:all-minilm-l6-v2/tokenizer.json") String tokenizerUri,
        String modelSha256,
        String tokenizerSha256,
        @DefaultValue("384") int dimensions,
        @DefaultValue("256") @Min(16) int maxTokens,
        @Min(1) Integer threads,
        @DefaultValue("") String queryPrefix,
        @DefaultValue("") String passagePrefix,
        @DefaultValue("en") List<String> languages,
        @DefaultValue("mean") OnnxEmbeddingModel.Pooling pooling) {

    private static final Set<String> ISO_LANGUAGES = Set.of(Locale.getISOLanguages());

    public EmbeddingProperties {
        if (threads == null) {
            threads = Runtime.getRuntime().availableProcessors();
        }
        languages = languages == null || languages.isEmpty() ? List.of("en")
                : languages.stream().map(language -> language.strip().toLowerCase(Locale.ROOT)).distinct().toList();
        for (String language : languages) {
            if (!ISO_LANGUAGES.contains(language)) {
                throw new IllegalArgumentException("jeap.context.embedding.languages: '" + language
                        + "' is not a two-letter ISO 639-1 language code such as en or de");
            }
        }
    }

    /** How the model pools, how it expects its inputs, and the languages it was configured for. */
    OnnxEmbeddingModel.Profile profile() {
        return new OnnxEmbeddingModel.Profile(pooling, queryPrefix, passagePrefix, languages);
    }
}
