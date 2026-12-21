package ch.admin.bit.jeap.context.embedding;

import ch.admin.bit.jeap.context.domain.indexing.EmbeddingIdentity;
import ai.djl.huggingface.tokenizers.Encoding;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A Spring AI {@link EmbeddingModel} computing sentence embeddings locally on the CPU: a Hugging Face tokenizer, an
 * ONNX sentence-transformer, pooling of its token embeddings - their mean over the attention mask, or the first
 * token's ({@link Pooling}) - and L2 normalisation.
 * <p>
 * <b>Why not Spring AI's {@code TransformersEmbeddingModel}.</b> It does the same, but pools with DJL's PyTorch
 * engine, which downloads its native library (about 200 MB) on first use - a runtime download the service must not
 * depend on, for a computation of a few lines. This model needs ONNX Runtime and the tokenizer only, whose native
 * libraries ship in their jars.
 * <p>
 * Sentence-transformers pooled either way fit - all-MiniLM-L6-v2, multilingual-e5 and paraphrase-multilingual-MiniLM
 * by the mean, granite-embedding by the first token; the first output of the model holds the embedding of each
 * token, as in the ONNX exports of all of them. A model trained with markers in
 * front of queries and passages gets them from its {@link Profile}; the {@link EmbeddingModel} methods embed texts as
 * they are, the domain adds the markers ({@link EmbeddingIdentity#query}, {@link EmbeddingIdentity#passage}).
 */
public class OnnxEmbeddingModel implements EmbeddingModel, EmbeddingIdentity, AutoCloseable {

    private static final String INPUT_IDS = "input_ids";
    private static final String ATTENTION_MASK = "attention_mask";
    private static final String TOKEN_TYPE_IDS = "token_type_ids";
    private static final String DIMENSIONS_PROBE = "How many dimensions does this model produce?";

    /** How a vector is made of the token embeddings: as the model was trained (its {@code 1_Pooling/config.json}). */
    public enum Pooling {
        /** The mean of the token embeddings the attention mask marks as real tokens. */
        MEAN,
        /** The embedding of the first token ({@code [CLS]}, {@code <s>}). */
        CLS
    }

    /**
     * How the model is used: how it pools, how it expects its inputs, and what it was configured for.
     *
     * @param pooling       how the token embeddings become one vector
     * @param queryPrefix   put in front of a search query (multilingual-e5: {@code "query: "})
     * @param passagePrefix put in front of an indexed passage (multilingual-e5: {@code "passage: "})
     * @param languages     the languages the model understands, as ISO 639 codes
     */
    public record Profile(Pooling pooling, String queryPrefix, String passagePrefix, List<String> languages) {

        /** Mean pooling, texts as they are, in English: all-MiniLM-L6-v2. */
        public static final Profile ENGLISH = new Profile(Pooling.MEAN, "", "", List.of("en"));

        public Profile {
            pooling = pooling == null ? Pooling.MEAN : pooling;
            queryPrefix = queryPrefix == null ? "" : queryPrefix;
            passagePrefix = passagePrefix == null ? "" : passagePrefix;
            languages = List.copyOf(languages);
        }
    }

    private final HuggingFaceTokenizer tokenizer;
    private final OrtEnvironment environment;
    private final OrtSession session;
    private final int dimensions;
    private final Profile profile;
    private final String fingerprint;

    /**
     * A model used like all-MiniLM-L6-v2: mean pooling, texts as they are, English ({@link Profile#ENGLISH}).
     *
     * @param model         the ONNX model
     * @param tokenizerJson the Hugging Face {@code tokenizer.json}
     * @param dimensions    the dimensions of the model's vectors: checked against what it produces
     * @param threads       threads ONNX Runtime computes one batch with (intra-op parallelism)
     */
    public OnnxEmbeddingModel(byte[] model, byte[] tokenizerJson, int maxTokens, int dimensions, int threads) {
        this(model, tokenizerJson, maxTokens, dimensions, threads, Profile.ENGLISH);
    }

    /**
     * @param model         the ONNX model
     * @param tokenizerJson the Hugging Face {@code tokenizer.json}
     * @param dimensions    the dimensions of the model's vectors: checked against what it produces
     * @param threads       threads ONNX Runtime computes one batch with (intra-op parallelism)
     * @param profile       how the model pools and expects its inputs ({@link Profile#ENGLISH} for all-MiniLM-L6-v2)
     */
    public OnnxEmbeddingModel(byte[] model, byte[] tokenizerJson, int maxTokens, int dimensions, int threads,
                              Profile profile) {
        this.profile = profile;
        try {
            this.tokenizer = HuggingFaceTokenizer.newInstance(new ByteArrayInputStream(tokenizerJson), Map.of(
                    "padding", "true",
                    "truncation", "true",
                    "maxLength", String.valueOf(maxTokens)));
            this.environment = OrtEnvironment.getEnvironment();
            try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
                options.setIntraOpNumThreads(threads);
                this.session = environment.createSession(model, options);
            }
        } catch (IOException | OrtException e) {
            throw new IllegalStateException("The embedding model could not be loaded: " + e.getMessage(), e);
        }
        int produced;
        try {
            produced = embedBatch(List.of(DIMENSIONS_PROBE))[0].length;
        } catch (RuntimeException e) {
            close(session, tokenizer);
            throw e;
        }
        if (produced != dimensions) {
            close(session, tokenizer);
            throw new IllegalStateException(
                    "The embedding model produces vectors of %d dimensions, not the configured %d"
                    .formatted(produced, dimensions));
        }
        this.dimensions = dimensions;
        // pooling and passage prefix change every stored vector; with mean pooling and without a prefix, the
        // fingerprint stays that of the versions before them, so their indexes keep their embeddings
        this.fingerprint = profile.pooling().name().toLowerCase(Locale.ROOT) + "-l2-v1:"
                + ModelResources.hash(model) + ":" + ModelResources.hash(tokenizerJson) + ":" + maxTokens + ":"
                + dimensions + (profile.passagePrefix().isEmpty() ? "" : ":passage=" + profile.passagePrefix());
    }

    @Override
    public String fingerprint() {
        return fingerprint;
    }

    @Override
    public String query(String text) {
        return profile.queryPrefix() + text;
    }

    @Override
    public String passage(String text) {
        return profile.passagePrefix() + text;
    }

    @Override
    public List<String> languages() {
        return profile.languages();
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<String> texts = request.getInstructions();
        if (texts.isEmpty()) {
            return new EmbeddingResponse(List.of());
        }
        float[][] vectors = embedBatch(texts);
        List<Embedding> embeddings = new ArrayList<>(vectors.length);
        for (int i = 0; i < vectors.length; i++) {
            embeddings.add(new Embedding(vectors[i], i));
        }
        return new EmbeddingResponse(embeddings);
    }

    @Override
    public float[] embed(Document document) {
        return embed(document.getText());
    }

    @Override
    public int dimensions() {
        return dimensions;
    }

    private float[][] embedBatch(List<String> texts) {
        Encoding[] encodings = tokenizer.batchEncode(texts);
        int length = encodings[0].getIds().length;
        long[][] ids = new long[encodings.length][];
        long[][] mask = new long[encodings.length][];
        long[][] types = new long[encodings.length][];
        for (int i = 0; i < encodings.length; i++) {
            ids[i] = encodings[i].getIds();
            mask[i] = encodings[i].getAttentionMask();
            types[i] = encodings[i].getTypeIds();
        }
        Map<String, OnnxTensor> tensors = new HashMap<>();
        try {
            tensors.put(INPUT_IDS, OnnxTensor.createTensor(environment, ids));
            tensors.put(ATTENTION_MASK, OnnxTensor.createTensor(environment, mask));
            if (session.getInputNames().contains(TOKEN_TYPE_IDS)) {
                tensors.put(TOKEN_TYPE_IDS, OnnxTensor.createTensor(environment, types));
            }
            try (OrtSession.Result result = session.run(tensors)) {
                OnnxValue output = result.get(0);
                if (!(output.getValue() instanceof float[][][] tokenEmbeddings)) {
                    throw new IllegalStateException("The first output of the embedding model is not the embedding "
                            + "of each token, but " + output.getInfo());
                }
                return profile.pooling() == Pooling.CLS ? first(tokenEmbeddings) : pool(tokenEmbeddings, mask, length);
            }
        } catch (OrtException e) {
            throw new IllegalStateException("Computing embeddings failed: " + e.getMessage(), e);
        } finally {
            tensors.values().forEach(OnnxTensor::close);
        }
    }

    /** The embedding of the first token, normalised to unit length. */
    static float[][] first(float[][][] tokenEmbeddings) {
        float[][] pooled = new float[tokenEmbeddings.length][];
        for (int i = 0; i < tokenEmbeddings.length; i++) {
            pooled[i] = normalised(tokenEmbeddings[i][0].clone());
        }
        return pooled;
    }

    private static float[] normalised(float[] vector) {
        double norm = 0;
        for (float value : vector) {
            norm += value * value;
        }
        norm = Math.sqrt(norm);
        for (int d = 0; d < vector.length; d++) {
            vector[d] = norm == 0 ? 0 : (float) (vector[d] / norm);
        }
        return vector;
    }

    /** Mean of the token embeddings the attention mask marks as real tokens, normalised to unit length. */
    static float[][] pool(float[][][] tokenEmbeddings, long[][] mask, int length) {
        float[][] pooled = new float[tokenEmbeddings.length][];
        for (int i = 0; i < tokenEmbeddings.length; i++) {
            int width = tokenEmbeddings[i][0].length;
            float[] sum = new float[width];
            int count = 0;
            for (int t = 0; t < length; t++) {
                if (mask[i][t] == 0) {
                    continue;
                }
                count++;
                for (int d = 0; d < width; d++) {
                    sum[d] += tokenEmbeddings[i][t][d];
                }
            }
            for (int d = 0; d < width; d++) {
                sum[d] /= Math.max(1, count);
            }
            pooled[i] = normalised(sum);
        }
        return pooled;
    }

    @Override
    public void close() throws OrtException {
        session.close();
        tokenizer.close();
    }

    private static void close(OrtSession session, HuggingFaceTokenizer tokenizer) {
        try {
            session.close();
        } catch (OrtException e) {
            // the model failed its check already; that is the error to report
        }
        tokenizer.close();
    }
}
