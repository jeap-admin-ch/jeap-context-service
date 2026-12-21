package ch.admin.bit.jeap.context.domain.indexing;

import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.InitializingBean;

import java.util.OptionalInt;

/**
 * Fails the startup if the embedding model's vectors do not fit the index: with another number of dimensions than
 * the schema stores, every indexing run and every search would fail - but only when it runs.
 */
public class EmbeddingDimensionsCheck implements InitializingBean {

    private final EmbeddingModel embeddingModel;
    private final IndexRepository index;

    public EmbeddingDimensionsCheck(EmbeddingModel embeddingModel, IndexRepository index) {
        this.embeddingModel = embeddingModel;
        this.index = index;
    }

    @Override
    public void afterPropertiesSet() {
        OptionalInt stored = index.embeddingDimensions();
        if (stored.isEmpty()) {
            return;
        }
        int produced = embeddingModel.dimensions();
        if (produced != stored.getAsInt()) {
            throw new IllegalStateException("""
                    The embedding model produces vectors of %d dimensions, but the index stores %d: configure a model \
                    with %d dimensions, or change the database schema first""".formatted(
                    produced, stored.getAsInt(), stored.getAsInt()));
        }
    }
}
