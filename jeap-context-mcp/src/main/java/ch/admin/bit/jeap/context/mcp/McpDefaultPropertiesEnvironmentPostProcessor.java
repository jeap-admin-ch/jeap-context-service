package ch.admin.bit.jeap.context.mcp;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.ResourcePropertySource;

import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * Puts the MCP server settings of the indexing service into the environment before
 * anything reads it. Added last, so anything an instance configures wins.
 */
public class McpDefaultPropertiesEnvironmentPostProcessor implements EnvironmentPostProcessor {

    static final String RESOURCE = "jeapIndexingMcpDefaultProperties.properties";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        try {
            environment.getPropertySources().addLast(
                    new ResourcePropertySource("jeapIndexingMcpDefaultProperties", new ClassPathResource(RESOURCE)));
        } catch (IOException e) {
            throw new UncheckedIOException("The default properties of the indexing service (%s) could not be read."
                    .formatted(RESOURCE), e);
        }
    }
}
