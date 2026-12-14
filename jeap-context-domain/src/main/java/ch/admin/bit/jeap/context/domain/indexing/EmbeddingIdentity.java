package ch.admin.bit.jeap.context.domain.indexing;

/** Identifies compatible vectors when deciding whether to reuse a file's stored embeddings. */
public interface EmbeddingIdentity {
    String fingerprint();
}
