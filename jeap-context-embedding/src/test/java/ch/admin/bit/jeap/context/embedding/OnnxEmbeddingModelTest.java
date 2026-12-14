package ch.admin.bit.jeap.context.embedding;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class OnnxEmbeddingModelTest {

    @Test
    void pool_averagesTheMaskedTokens_andNormalises() {
        float[][][] tokens = {{{3, 0}, {1, 4}, {100, 100}}};
        long[][] mask = {{1, 1, 0}};

        float[] pooled = OnnxEmbeddingModel.pool(tokens, mask, 3)[0];

        // mean of (3,0) and (1,4) is (2,2); the padding token is ignored
        assertThat(pooled[0]).isCloseTo((float) (1 / Math.sqrt(2)), within(1e-6f));
        assertThat(pooled[1]).isCloseTo((float) (1 / Math.sqrt(2)), within(1e-6f));
    }
}
