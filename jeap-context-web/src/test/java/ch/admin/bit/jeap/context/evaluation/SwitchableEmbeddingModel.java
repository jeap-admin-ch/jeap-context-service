package ch.admin.bit.jeap.context.evaluation;

import ch.admin.bit.jeap.context.domain.indexing.EmbeddingIdentity;
import ch.admin.bit.jeap.context.embedding.OnnxEmbeddingModel;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import java.util.List;

/**
 * The embedding model of the evaluation's context: the candidate being evaluated, switched between the runs, so that
 * all candidates are compared in one context, on one database, with the same indexing and search. It counts the
 * passages it embeds and the time that takes, for the throughput of each candidate. Every candidate has 384
 * dimensions, as the schema.
 */
final class SwitchableEmbeddingModel implements EmbeddingModel, EmbeddingIdentity {

    private volatile OnnxEmbeddingModel current;
    private long embeddedTexts;
    private long embeddingNanos;

    void use(OnnxEmbeddingModel model) {
        this.current = model;
        synchronized (this) {
            embeddedTexts = 0;
            embeddingNanos = 0;
        }
    }

    /** The texts embedded since the current model was switched to, and the time that took. */
    synchronized Throughput throughput() {
        return new Throughput(embeddedTexts, embeddingNanos);
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        long started = System.nanoTime();
        EmbeddingResponse response = model().call(request);
        long took = System.nanoTime() - started;
        synchronized (this) {
            embeddedTexts += request.getInstructions().size();
            embeddingNanos += took;
        }
        return response;
    }

    @Override
    public float[] embed(Document document) {
        return model().embed(document);
    }

    @Override
    public int dimensions() {
        return 384;
    }

    /** Constant: every run of the evaluation indexes with {@code force}, nothing is reused between candidates. */
    @Override
    public String fingerprint() {
        return "embedding-evaluation";
    }

    @Override
    public String query(String text) {
        return model().query(text);
    }

    @Override
    public String passage(String text) {
        return model().passage(text);
    }

    /** None before a candidate is selected: the tools are registered at startup, before any. */
    @Override
    public List<String> languages() {
        OnnxEmbeddingModel model = current;
        return model == null ? List.of() : model.languages();
    }

    private OnnxEmbeddingModel model() {
        OnnxEmbeddingModel model = current;
        if (model == null) {
            throw new IllegalStateException("No candidate model is selected yet");
        }
        return model;
    }

    record Throughput(long texts, long nanos) {

        double perSecond() {
            return nanos == 0 ? 0 : texts / (nanos / 1e9);
        }
    }
}
