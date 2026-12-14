package ch.admin.bit.jeap.context.web;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * The jEAP indexing service: it indexes the source code and documentation of configured Git repositories and makes
 * them searchable for agents over MCP. The domain and the adapters contribute themselves through their
 * auto-configurations; this module adds the REST API and its security.
 */
@SpringBootApplication
public class ContextServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(ContextServiceApplication.class, args);
    }
}
