package ch.admin.bit.jeap.context.embedding;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * The real all-MiniLM-L6-v2 model, as the service uses it by default: from the classpath, no network needed.
 */
class OnnxEmbeddingModelRealModelTest {

    private static final List<String> TEXTS = List.of(
            "How is the service deployed?",
            "The orders service is deployed as an ECS service with two tasks.",
            ".order-list { color: darkslategray; list-style: square; }",
            "OrderDto findOrderById(@PathVariable String orderId) { return OrderDto.from(repository.findById(orderId)); }");

    private static OnnxEmbeddingModel model;

    @BeforeAll
    static void loadTheDefaultModel() {
        model = load(defaults().threads());
    }

    @AfterAll
    static void close() throws Exception {
        model.close();
    }

    @Test
    void defaultModel_comesFromTheClasspath_andEmbedsMeaning() {
        assertThat(defaults().modelUri()).startsWith("classpath:");

        List<float[]> vectors = model.embed(TEXTS);

        assertThat(vectors).allSatisfy(vector -> {
            assertThat(vector).hasSize(384);
            assertThat(dot(vector, vector)).isCloseTo(1.0, within(1e-4));
        });
        assertThat(dot(vectors.get(0), vectors.get(1))).isGreaterThan(dot(vectors.get(0), vectors.get(2)) + 0.1);
        // one text alone and in a padded batch embed the same
        assertThat(dot(model.embed(TEXTS.getFirst()), vectors.getFirst())).isCloseTo(1.0, within(1e-4));
    }

    @Test
    void defaultThreads_areAllProcessors_andTheThreadCountDoesNotChangeTheVectors() throws Exception {
        assertThat(defaults().threads()).isEqualTo(Runtime.getRuntime().availableProcessors());

        try (OnnxEmbeddingModel singleThreaded = load(1)) {
            List<float[]> expected = singleThreaded.embed(TEXTS);
            List<float[]> actual = model.embed(TEXTS);
            for (int i = 0; i < TEXTS.size(); i++) {
                assertThat(dot(actual.get(i), expected.get(i))).isCloseTo(1.0, within(1e-5));
            }
        }
    }

    private static OnnxEmbeddingModel load(int threads) {
        String modelUri = defaults().modelUri();
        String tokenizerUri = defaults().tokenizerUri();
        DefaultResourceLoader loader = new DefaultResourceLoader();
        return new OnnxEmbeddingModel(ModelResources.read(loader, modelUri, null),
                ModelResources.read(loader, tokenizerUri, null), defaults().maxTokens(),
                defaults().dimensions(), threads);
    }

    private static EmbeddingProperties defaults() {
        return new Binder(new MapConfigurationPropertySource(Map.of()))
                .bindOrCreate("jeap.context.embedding", EmbeddingProperties.class);
    }

    private static double dot(float[] a, float[] b) {
        double sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += a[i] * b[i];
        }
        return sum;
    }
}
