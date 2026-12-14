package ch.admin.bit.jeap.context.testsupport;

import ch.admin.bit.jeap.context.domain.ingest.IdentifierTerms;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import java.util.ArrayList;
import java.util.List;

/**
 * A deterministic stand-in for the embedding model: a bag of the text's terms, hashed into 384 dimensions and
 * normalised. Texts sharing terms are similar, so semantic search behaves predictably, and no model has to be
 * downloaded. A text containing {@link #FAIL_MARKER} makes it fail, to test failed indexing runs.
 */
public class HashingEmbeddingModel implements EmbeddingModel {

    public static final String FAIL_MARKER = "FAIL_EMBEDDING_FOR_TEST";
    public static final int DIMENSIONS = 384;

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<Embedding> embeddings = new ArrayList<>();
        List<String> texts = request.getInstructions();
        for (int i = 0; i < texts.size(); i++) {
            embeddings.add(new Embedding(vector(texts.get(i)), i));
        }
        return new EmbeddingResponse(embeddings);
    }

    @Override
    public float[] embed(Document document) {
        return vector(document.getText());
    }

    @Override
    public int dimensions() {
        return DIMENSIONS;
    }

    public static float[] vector(String text) {
        if (text.contains(FAIL_MARKER)) {
            throw new IllegalStateException("embedding failed as requested by the test");
        }
        float[] vector = new float[DIMENSIONS];
        for (String term : IdentifierTerms.of(text)) {
            vector[Math.floorMod(term.hashCode(), DIMENSIONS)] += 1;
        }
        double norm = 0;
        for (float v : vector) {
            norm += v * v;
        }
        if (norm == 0) {
            vector[0] = 1;
            return vector;
        }
        for (int i = 0; i < vector.length; i++) {
            vector[i] = (float) (vector[i] / Math.sqrt(norm));
        }
        return vector;
    }
}
