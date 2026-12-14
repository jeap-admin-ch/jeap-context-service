package ch.admin.bit.jeap.context.git;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery;
import ch.admin.bit.jeap.context.domain.port.RepositorySnapshots;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@EnableConfigurationProperties(GitProperties.class)
public class IndexingGitConfiguration {

    @Bean
    GitCredentials gitCredentials(GitProperties properties) {
        return new GitCredentials(properties);
    }

    @Bean
    RepositorySnapshots jGitRepositorySnapshots(GitProperties properties, GitCredentials credentials,
                                                IndexingProperties indexing) {
        return new JGitRepositorySnapshots(properties, credentials, indexing);
    }

    @Bean
    RepositoryDiscovery gitRepositoryDiscovery(GitCredentials credentials, IndexingProperties indexing) {
        return new GitRepositoryDiscovery(credentials, indexing);
    }
}
