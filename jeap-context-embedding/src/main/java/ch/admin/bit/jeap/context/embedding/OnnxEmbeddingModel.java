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
import java.util.Map;

/**
 * A Spring AI {@link EmbeddingModel} computing sentence embeddings locally on the CPU: a Hugging Face tokenizer, an
 * ONNX sentence-transformer, mean pooling over the attention mask and L2 normalisation.
 * <p>
 * <b>Why not Spring AI's {@code TransformersEmbeddingModel}.</b> It does the same, but pools with DJL's PyTorch
 * engine, which downloads its native library (about 200 MB) on first use - a runtime download the service must not
 * depend on, for a computation of a few lines. This model needs ONNX Runtime and the tokenizer only, whose native
 * libraries ship in their jars.
 */
public class OnnxEmbeddingModel implements EmbeddingModel, EmbeddingIdentity, AutoCloseable {

    private static final String INPUT_IDS = "input_ids";
    private static final String ATTENTION_MASK = "attention_mask";
    private static final String TOKEN_TYPE_IDS = "token_type_ids";

    private final HuggingFaceTokenizer tokenizer;
    private final OrtEnvironment environment;
    private final OrtSession session;
    private final int dimensions;
    private final String fingerprint;

    /**
     * @param model         the ONNX model
     * @param tokenizerJson the Hugging Face {@code tokenizer.json}
     * @param threads       threads ONNX Runtime computes one batch with (intra-op parallelism)
     */
    public OnnxEmbeddingModel(byte[] model, byte[] tokenizerJson, int maxTokens, int dimensions, int threads) {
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
        this.dimensions = dimensions;
        this.fingerprint = "mean-l2-v1:" + ModelResources.hash(model) + ":" + ModelResources.hash(tokenizerJson)
                + ":" + maxTokens + ":" + dimensions;
    }

    @Override
    public String fingerprint() {
        return fingerprint;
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
        Map<String, OnnxTensor> inputs = new HashMap<>();
        try {
            inputs.put(INPUT_IDS, OnnxTensor.createTensor(environment, ids));
            inputs.put(ATTENTION_MASK, OnnxTensor.createTensor(environment, mask));
            if (session.getInputNames().contains(TOKEN_TYPE_IDS)) {
                inputs.put(TOKEN_TYPE_IDS, OnnxTensor.createTensor(environment, types));
            }
            try (OrtSession.Result result = session.run(inputs)) {
                OnnxValue output = result.get(0);
                float[][][] tokenEmbeddings = (float[][][]) output.getValue();
                return pool(tokenEmbeddings, mask, length);
            }
        } catch (OrtException e) {
            throw new IllegalStateException("Computing embeddings failed: " + e.getMessage(), e);
        } finally {
            inputs.values().forEach(OnnxTensor::close);
        }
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
            double norm = 0;
            for (int d = 0; d < width; d++) {
                sum[d] /= Math.max(1, count);
                norm += sum[d] * sum[d];
            }
            norm = Math.sqrt(norm);
            for (int d = 0; d < width; d++) {
                sum[d] = norm == 0 ? 0 : (float) (sum[d] / norm);
            }
            pooled[i] = sum;
        }
        return pooled;
    }

    @Override
    public void close() throws OrtException {
        session.close();
        tokenizer.close();
    }
}
