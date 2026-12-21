package ch.admin.bit.jeap.context.domain;

import ch.admin.bit.jeap.context.domain.catalog.RepositoryCatalog;
import ch.admin.bit.jeap.context.domain.indexing.EmbeddingDimensionsCheck;
import ch.admin.bit.jeap.context.domain.indexing.IndexingJobs;
import ch.admin.bit.jeap.context.domain.indexing.IndexingSchedule;
import ch.admin.bit.jeap.context.domain.indexing.IndexingService;
import ch.admin.bit.jeap.context.domain.indexing.RepositoryOverview;
import ch.admin.bit.jeap.context.domain.ingest.ChunkingStrategies;
import ch.admin.bit.jeap.context.domain.ingest.ContentChunker;
import ch.admin.bit.jeap.context.domain.ingest.SymbolExtraction;
import ch.admin.bit.jeap.context.domain.ingest.SymbolExtractor;
import ch.admin.bit.jeap.context.domain.ingest.structure.CssChunker;
import ch.admin.bit.jeap.context.domain.ingest.structure.DockerfileChunker;
import ch.admin.bit.jeap.context.domain.ingest.structure.HclChunker;
import ch.admin.bit.jeap.context.domain.ingest.structure.JsonChunker;
import ch.admin.bit.jeap.context.domain.ingest.structure.MarkdownChunker;
import ch.admin.bit.jeap.context.domain.ingest.structure.XmlChunker;
import ch.admin.bit.jeap.context.domain.ingest.structure.YamlChunker;
import ch.admin.bit.jeap.context.domain.navigation.CodeNavigation;
import ch.admin.bit.jeap.context.domain.port.IndexRepository;
import ch.admin.bit.jeap.context.domain.search.HybridSearchService;
import ch.admin.bit.jeap.context.domain.search.TermStatistics;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * The domain's services and the built-in chunking strategies. The services need one adapter per port in
 * {@code ...domain.port}, contributed by the adapter modules' own auto-configurations; further chunking strategies
 * ({@link ContentChunker} beans, e.g. Tree-sitter) are collected from the context.
 */
@AutoConfiguration
@EnableConfigurationProperties(IndexingProperties.class)
@Import({RepositoryCatalog.class, IndexingService.class, IndexingJobs.class, IndexingSchedule.class,
        RepositoryOverview.class, HybridSearchService.class, CodeNavigation.class})
public class IndexingDomainConfiguration {

    @Bean
    EmbeddingDimensionsCheck embeddingDimensionsCheck(EmbeddingModel embeddingModel, IndexRepository index) {
        return new EmbeddingDimensionsCheck(embeddingModel, index);
    }

    @Bean
    TermStatistics termStatistics(IndexRepository index) {
        return new TermStatistics(index, TermStatistics.DELAY);
    }

    @Bean
    ChunkingStrategies chunkingStrategies(ObjectProvider<ContentChunker> chunkers, IndexingProperties properties) {
        return new ChunkingStrategies(chunkers.orderedStream().toList(), properties.indexing().chunkSize());
    }

    @Bean
    SymbolExtraction symbolExtraction(ObjectProvider<SymbolExtractor> extractors) {
        return new SymbolExtraction(extractors.orderedStream().toList());
    }

    @Bean
    ContentChunker markdownChunker() {
        return new MarkdownChunker();
    }

    @Bean
    ContentChunker yamlChunker() {
        return new YamlChunker();
    }

    @Bean
    ContentChunker jsonChunker() {
        return new JsonChunker();
    }

    @Bean
    ContentChunker dockerfileChunker() {
        return new DockerfileChunker();
    }

    @Bean
    ContentChunker hclChunker() {
        return new HclChunker();
    }

    @Bean
    ContentChunker cssChunker() {
        return new CssChunker();
    }

    @Bean
    ContentChunker xmlChunker() {
        return new XmlChunker();
    }
}
