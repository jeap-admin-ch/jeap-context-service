package ch.admin.bit.jeap.context.domain.indexing;

import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;

import java.util.OptionalInt;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EmbeddingDimensionsCheckTest {

    private final EmbeddingModel model = mock(EmbeddingModel.class);
    private final IndexRepository index = mock(IndexRepository.class);

    @Test
    void aModelOfTheSchemasSize_passes() {
        when(model.dimensions()).thenReturn(384);
        when(index.embeddingDimensions()).thenReturn(OptionalInt.of(384));

        assertThatCode(new EmbeddingDimensionsCheck(model, index)::afterPropertiesSet).doesNotThrowAnyException();
    }

    @Test
    void aModelOfAnotherSize_failsTheStartup() {
        when(model.dimensions()).thenReturn(768);
        when(index.embeddingDimensions()).thenReturn(OptionalInt.of(384));

        assertThatThrownBy(new EmbeddingDimensionsCheck(model, index)::afterPropertiesSet)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("The embedding model produces vectors of 768 dimensions, but the index stores 384");
    }

    @Test
    void aSchemaWithoutDimensions_acceptsAnyModel() {
        when(index.embeddingDimensions()).thenReturn(OptionalInt.empty());

        assertThatCode(new EmbeddingDimensionsCheck(model, index)::afterPropertiesSet).doesNotThrowAnyException();
    }
}
