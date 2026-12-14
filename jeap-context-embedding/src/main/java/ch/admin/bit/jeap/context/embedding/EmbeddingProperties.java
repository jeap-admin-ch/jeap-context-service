package ch.admin.bit.jeap.context.embedding;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The local embedding model, below {@code jeap.context.embedding}: an ONNX sentence-transformer and its Hugging Face
 * tokenizer. The default is all-MiniLM-L6-v2 from the classpath - a dependency of this module, so nothing is
 * downloaded at runtime. Another model can be given as files ({@code file:/models/...}, e.g. baked into an image).
 *
 * @param modelUri        location of the ONNX model
 * @param tokenizerUri    location of {@code tokenizer.json}
 * @param modelSha256     the SHA-256 the model must have, if set; the startup fails on any other
 * @param tokenizerSha256 the SHA-256 the tokenizer must have, if set
 * @param dimensions      dimensions of the vectors the model produces; must match the database schema
 * @param maxTokens       longer inputs are truncated by the tokenizer
 * @param threads         threads ONNX Runtime computes one batch with; all processors the JVM sees by default (in a
 *                        container its CPU limit, e.g. the vCPUs of an ECS task). ONNX Runtime's own default is one
 *                        per physical core, which leaves the hyperthreads of a vCPU idle
 */
@Validated
@ConfigurationProperties("jeap.context.embedding")
public record EmbeddingProperties(
        @DefaultValue("classpath:all-minilm-l6-v2.onnx") String modelUri,
        @DefaultValue("classpath:all-minilm-l6-v2-tokenizer.json") String tokenizerUri,
        String modelSha256,
        String tokenizerSha256,
        @DefaultValue("384") int dimensions,
        @DefaultValue("256") @Min(16) int maxTokens,
        @Min(1) Integer threads) {

    public EmbeddingProperties {
        if (threads == null) {
            threads = Runtime.getRuntime().availableProcessors();
        }
    }
}
