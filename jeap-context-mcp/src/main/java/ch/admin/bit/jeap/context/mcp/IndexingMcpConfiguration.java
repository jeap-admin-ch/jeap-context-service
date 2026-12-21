package ch.admin.bit.jeap.context.mcp;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * The MCP tools. The endpoint, its security and its limits come from the jEAP MCP starter; the server settings are
 * defaults of this module ({@link McpDefaultPropertiesEnvironmentPostProcessor}).
 */
@AutoConfiguration
@Import({IndexingTools.class, NavigationTools.class})
public class IndexingMcpConfiguration {

    /** Fills in the languages of the embedding model where the tool descriptions name them. */
    @Bean
    static BeanPostProcessor searchLanguages(ObjectProvider<EmbeddingModel> embeddingModel) {
        return new SearchLanguages(embeddingModel);
    }

    @Bean
    Boolean contextAnonymousAccess(Environment environment) {
        return environment.getProperty("jeap.mcp.security.anonymous-access", Boolean.class, false);
    }
}
