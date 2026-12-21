package ch.admin.bit.jeap.context.domain.indexing;

import org.springframework.ai.embedding.EmbeddingModel;

import java.util.List;

/**
 * What the domain needs to know of the embedding model beyond Spring AI's {@link EmbeddingModel}: which stored
 * vectors are compatible with it, how it expects a search query and an indexed passage to be written, and which
 * languages it was configured for. A model that does not implement it embeds texts as they are, is identified by its
 * class and declares no languages ({@link #of(EmbeddingModel)}).
 * <p>
 * Retrieval models such as multilingual-e5 are trained with a marker in front of the text - {@code "query: "} before
 * a search, {@code "passage: "} before an indexed text - and rank measurably worse without it.
 */
public interface EmbeddingIdentity {

    /**
     * Identifies compatible vectors: files are reused only from a revision embedded under the same fingerprint, so it
     * changes with everything that changes a stored vector - the model, its tokenizer, its limits, its pooling and
     * {@link #passage(String)}.
     */
    String fingerprint();

    /** The text to embed for a search query. */
    default String query(String text) {
        return text;
    }

    /** The text to embed for an indexed passage (a chunk). */
    default String passage(String text) {
        return text;
    }

    /**
     * The languages the model was configured for, as ISO 639 codes ({@code en}, {@code de}): those of the questions
     * the semantic search understands and of the content it finds. Empty if unknown.
     */
    default List<String> languages() {
        return List.of();
    }

    /** The model's identity, or one by its class name for a model that declares none. */
    static EmbeddingIdentity of(EmbeddingModel model) {
        if (model instanceof EmbeddingIdentity identity) {
            return identity;
        }
        String name = model.getClass().getName();
        return () -> name;
    }
}
