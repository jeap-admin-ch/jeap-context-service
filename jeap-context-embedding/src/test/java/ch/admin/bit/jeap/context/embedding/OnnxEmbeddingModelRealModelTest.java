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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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

    @Test
    void withoutPrefixes_textsAreEmbeddedAsTheyAre_andTheFingerprintIsThatOfEarlierVersions() {
        assertThat(model.query("How is it deployed?")).isEqualTo("How is it deployed?");
        assertThat(model.passage("It is deployed with two tasks.")).isEqualTo("It is deployed with two tasks.");
        assertThat(model.languages()).containsExactly("en");
        // indexes built before the prefixes existed keep their embeddings
        assertThat(model.fingerprint()).matches("mean-l2-v1:[0-9a-f]{64}:[0-9a-f]{64}:256:384");
    }

    @Test
    void prefixes_areAddedToQueriesAndPassages_andThePassagePrefixChangesTheFingerprint() throws Exception {
        OnnxEmbeddingModel.Profile e5 = new OnnxEmbeddingModel.Profile(OnnxEmbeddingModel.Pooling.MEAN, "query: ",
                "passage: ", List.of("en", "de"));
        try (OnnxEmbeddingModel prefixed = load(1, e5);
             OnnxEmbeddingModel queryOnly = load(1, new OnnxEmbeddingModel.Profile(null, "query: ", "", List.of("en")))) {
            assertThat(prefixed.query("How is it deployed?")).isEqualTo("query: How is it deployed?");
            assertThat(prefixed.passage("It is deployed.")).isEqualTo("passage: It is deployed.");
            assertThat(prefixed.languages()).containsExactly("en", "de");

            assertThat(prefixed.fingerprint()).isNotEqualTo(model.fingerprint()).endsWith(":passage=passage: ");
            // a query prefix changes no stored vector
            assertThat(queryOnly.fingerprint()).isEqualTo(model.fingerprint());
        }
    }

    @Test
    void clsPooling_takesTheFirstToken_andIsPartOfTheFingerprint() throws Exception {
        try (OnnxEmbeddingModel cls = load(1, new OnnxEmbeddingModel.Profile(OnnxEmbeddingModel.Pooling.CLS, "", "",
                List.of("en")))) {
            float[] vector = cls.embed(TEXTS.getFirst());

            assertThat(dot(vector, vector)).isCloseTo(1.0, within(1e-4));
            assertThat(dot(vector, model.embed(TEXTS.getFirst()))).isLessThan(0.99);
            assertThat(cls.fingerprint()).startsWith("cls-l2-v1:");
        }
        assertThat(bind(Map.of("jeap.context.embedding.pooling", "cls")).profile().pooling())
                .isEqualTo(OnnxEmbeddingModel.Pooling.CLS);
        assertThat(defaults().profile().pooling()).isEqualTo(OnnxEmbeddingModel.Pooling.MEAN);
    }

    @Test
    void configuredDimensions_otherThanTheModelProduces_failTheStartup() {
        DefaultResourceLoader loader = new DefaultResourceLoader();
        byte[] onnx = ModelResources.read(loader, defaults().modelUri(), null);
        byte[] tokenizer = ModelResources.read(loader, defaults().tokenizerUri(), null);

        assertThatThrownBy(() -> new OnnxEmbeddingModel(onnx, tokenizer, 256, 768, 1,
                OnnxEmbeddingModel.Profile.ENGLISH))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("The embedding model produces vectors of 384 dimensions, not the configured 768");
    }

    @Test
    void aModelWithoutAProfile_isUsedLikeAllMiniLm() throws Exception {
        DefaultResourceLoader loader = new DefaultResourceLoader();
        byte[] onnx = ModelResources.read(loader, defaults().modelUri(), null);
        byte[] tokenizer = ModelResources.read(loader, defaults().tokenizerUri(), null);

        try (OnnxEmbeddingModel withoutProfile = new OnnxEmbeddingModel(onnx, tokenizer, defaults().maxTokens(),
                defaults().dimensions(), 1)) {
            assertThat(withoutProfile.fingerprint()).isEqualTo(model.fingerprint());
            assertThat(withoutProfile.languages()).containsExactly("en");
            assertThat(withoutProfile.query(TEXTS.getFirst())).isEqualTo(TEXTS.getFirst());
        }
    }

    @Test
    void languages_areIsoCodes() {
        assertThat(bind(Map.of("jeap.context.embedding.languages", "EN, de")).languages()).containsExactly("en", "de");
        assertThatThrownBy(() -> bind(Map.of("jeap.context.embedding.languages", "english")))
                .hasRootCauseMessage("jeap.context.embedding.languages: 'english' is not a two-letter ISO 639-1 "
                        + "language code such as en or de");
    }

    private static OnnxEmbeddingModel load(int threads) {
        return load(threads, OnnxEmbeddingModel.Profile.ENGLISH);
    }

    private static OnnxEmbeddingModel load(int threads, OnnxEmbeddingModel.Profile profile) {
        String modelUri = defaults().modelUri();
        String tokenizerUri = defaults().tokenizerUri();
        DefaultResourceLoader loader = new DefaultResourceLoader();
        return new OnnxEmbeddingModel(ModelResources.read(loader, modelUri, null),
                ModelResources.read(loader, tokenizerUri, null), defaults().maxTokens(),
                defaults().dimensions(), threads, profile);
    }

    private static EmbeddingProperties defaults() {
        return bind(Map.of());
    }

    private static EmbeddingProperties bind(Map<String, String> properties) {
        return new Binder(new MapConfigurationPropertySource(properties))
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
