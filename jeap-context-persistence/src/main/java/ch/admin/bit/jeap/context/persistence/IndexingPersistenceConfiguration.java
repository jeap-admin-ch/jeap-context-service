package ch.admin.bit.jeap.context.persistence;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.port.CatalogStore;
import ch.admin.bit.jeap.context.domain.port.ChunkRetrieval;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.port.IndexingQueue;
import ch.admin.bit.jeap.context.domain.port.SymbolRepository;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The index in PostgreSQL with pgvector. The schema is created by Flyway from {@code db/migration}.
 */
@AutoConfiguration
public class IndexingPersistenceConfiguration {

    @Bean
    IndexRepository jdbcIndexRepository(JdbcTemplate jdbc, TransactionTemplate transaction,
                                        IndexingProperties properties) {
        return new JdbcIndexRepository(jdbc, transaction, properties.indexing().leaseTimeout());
    }

    @Bean
    IndexingQueue jdbcIndexingQueue(JdbcTemplate jdbc, IndexingProperties properties) {
        return new JdbcIndexingQueue(jdbc, properties.indexing().leaseTimeout());
    }

    @Bean
    CatalogStore jdbcCatalogStore(JdbcTemplate jdbc, TransactionTemplate transaction) {
        return new JdbcCatalogStore(jdbc, transaction);
    }

    @Bean
    SymbolRepository jdbcSymbolRepository(JdbcTemplate jdbc) {
        return new JdbcSymbolRepository(jdbc);
    }

    @Bean
    ChunkRetrieval pgvectorChunkRetrieval(JdbcTemplate jdbc) {
        return new PgvectorChunkRetrieval(jdbc);
    }
}
