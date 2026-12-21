package ch.admin.bit.jeap.context.embedding;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ResourceLoader;

/**
 * The local embedding model, unless the application provides its own {@link EmbeddingModel} - which is how the
 * tests replace it, and how an instance could use another Spring AI model.
 */
@AutoConfiguration
@EnableConfigurationProperties(EmbeddingProperties.class)
public class EmbeddingAutoConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(EmbeddingModel.class)
    OnnxEmbeddingModel onnxEmbeddingModel(EmbeddingProperties properties, ResourceLoader resourceLoader) {
        return new OnnxEmbeddingModel(
                ModelResources.read(resourceLoader, properties.modelUri(), properties.modelSha256()),
                ModelResources.read(resourceLoader, properties.tokenizerUri(), properties.tokenizerSha256()),
                properties.maxTokens(),
                properties.dimensions(),
                properties.threads(),
                properties.profile());
    }
}
