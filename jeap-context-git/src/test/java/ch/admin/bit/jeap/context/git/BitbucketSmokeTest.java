package ch.admin.bit.jeap.context.git;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.DiscoveredRepository;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.Found;
import ch.admin.bit.jeap.context.domain.port.RepositorySnapshots;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lists a project of a real Bitbucket server and clones one of its repositories - opt-in, as it needs the network
 * of the server:
 * <pre>
 * ./mvnw test -pl jeap-context-git -Dtest=BitbucketSmokeTest -Dbitbucket.smoke=true \
 *     -Dbitbucket.url=https://bitbucket.example.org [-Dbitbucket.project=JEAP] [-Dbitbucket.repository=slug]
 * </pre>
 * Anonymously by default, so the project must be readable anonymously; with a token in the environment variable
 * {@code BITBUCKET_TOKEN}, as credentials of the type {@code bitbucket-token}. The repository cloned is the first that
 * is not archived, or the one named.
 */
@EnabledIfSystemProperty(named = "bitbucket.smoke", matches = "true")
class BitbucketSmokeTest {

    @TempDir
    Path temp;

    @Test
    void listsAProject_andClonesOneOfItsRepositories() throws Exception {
        String server = java.util.Objects.requireNonNull(System.getProperty("bitbucket.url"), "Set -Dbitbucket.url");
        String project = System.getProperty("bitbucket.project", "JEAP");
        String token = System.getenv("BITBUCKET_TOKEN");
        Map<String, GitProperties.Credentials> credentials = token == null || token.isBlank() ? Map.of()
                : Map.of("bitbucket", new GitProperties.Credentials(GitProperties.Type.BITBUCKET_TOKEN, null, null,
                server, null, token));
        String name = credentials.isEmpty() ? null : "bitbucket";
        IndexingProperties.Source source = new IndexingProperties.Source(null, project, name,
                name == null ? server : null, null, null, false, false, null, null, null, "default");
        GitProperties git = new GitProperties(temp, Duration.ofMinutes(2), credentials);
        GitCredentials gitCredentials = new GitCredentials(git);
        IndexingProperties indexing = new IndexingProperties(List.of(), List.of(source), null, null);

        Found found = new GitRepositoryDiscovery(gitCredentials, indexing).list(source);

        System.out.printf("%s: %d repositories %s, %d unavailable %s%n", source.key(), found.repositories().size(),
                found.repositories().stream().map(DiscoveredRepository::name).toList(), found.unavailable().size(),
                found.unavailable());
        assertThat(found.repositories()).isNotEmpty();
        String slug = System.getProperty("bitbucket.repository");
        DiscoveredRepository first = found.repositories().stream()
                .filter(repository -> slug == null ? !repository.archived() : repository.name().equals(slug))
                .findFirst().orElseThrow();
        assertThat(first.cloneUri()).startsWith(server).doesNotContain("@");
        IndexingProperties.Repository repository = new IndexingProperties.Repository("smoke", first.cloneUri(), null,
                null, name, null, "default");
        try (RepositorySnapshots.Snapshot snapshot = new JGitRepositorySnapshots(git, gitCredentials, indexing)
                .open(repository)) {
            System.out.printf("%s: %s at %s%n", first.name(), snapshot.branch(), snapshot.commitSha());
            assertThat(snapshot.commitSha()).hasSize(40);
        }
    }
}
