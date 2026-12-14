package ch.admin.bit.jeap.context.git;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.port.RepositorySnapshots;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.transport.CredentialItem;
import org.eclipse.jgit.transport.URIish;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * Snapshots of local repositories, fetched through {@code file://} like remote ones: an empty repository is no failure.
 * And how a Bitbucket token reaches a Git server over HTTP.
 */
class JGitRepositorySnapshotsTest {

    private static final String BITBUCKET_TOKEN = "bitbucket-project-token";

    @TempDir
    Path temp;

    @Test
    void aRepositoryWithACommit_isFetched_fromItsDefaultBranch() throws Exception {
        String uri = repository("filled", true);

        try (RepositorySnapshots.Snapshot snapshot = snapshots(List.of()).open(repository(uri, null))) {
            List<String> paths = new ArrayList<>();
            snapshot.forEachEntry(entry -> paths.add(entry.path()));

            assertThat(snapshot.branch()).isEqualTo("main");
            assertThat(snapshot.commitSha()).hasSize(40);
            assertThat(paths).containsExactly("README.md");
        }
    }

    @Test
    void anEmptyRepository_isReportedAsEmpty_withoutAndWithBranch() throws Exception {
        String uri = repository("empty", false);
        JGitRepositorySnapshots snapshots = snapshots(List.of());

        assertThatExceptionOfType(RepositorySnapshots.EmptyRepositoryException.class)
                .isThrownBy(() -> snapshots.open(repository(uri, null)))
                .withMessage("The repository 'repo' has no commit");
        assertThatExceptionOfType(RepositorySnapshots.EmptyRepositoryException.class)
                .isThrownBy(() -> snapshots.open(repository(uri, "main")));
        // nothing of the attempts is left in the work directory
        try (var left = Files.list(temp.resolve("work"))) {
            assertThat(left).isEmpty();
        }
    }

    @Test
    void aMissingBranchOfARepositoryWithCommits_isAFailure() throws Exception {
        String uri = repository("filled", true);

        assertThatExceptionOfType(GitSnapshotException.class)
                .isThrownBy(() -> snapshots(List.of()).open(repository(uri, "no-such-branch")))
                .withMessageStartingWith("Cloning the repository 'repo' failed");
    }

    @Test
    void aRepositoryThatDoesNotExist_isAFailure_notEmpty() {
        String uri = temp.resolve("missing").toUri().toString();

        assertThatExceptionOfType(GitSnapshotException.class)
                .isThrownBy(() -> snapshots(List.of()).open(repository(uri, null)));
    }

    @Test
    void aConfiguredRepositoryReferringToUnknownCredentials_failsTheStartup() {
        IndexingProperties.Repository repository = new IndexingProperties.Repository("private-repo",
                "https://github.com/org/private-repo.git", null, null, "missing", null, "default");

        assertThatIllegalStateException().isThrownBy(() -> snapshots(List.of(repository)))
                .withMessage("The repository 'private-repo' refers to the credentials 'missing', which are not "
                        + "configured in jeap.context.git.credentials");
    }

    @Test
    void aBitbucketToken_isSentAsBearer_onTheFetchAndOnListingTheRemote() throws Exception {
        List<String> authorizations = new CopyOnWriteArrayList<>();
        HttpServer server = gitServer(authorizations);
        try {
            String host = "http://localhost:" + server.getAddress().getPort();
            JGitRepositorySnapshots snapshots = snapshots(List.of(), Map.of("bitbucket", bitbucketToken(host)));
            IndexingProperties.Repository repository = new IndexingProperties.Repository("repo",
                    host + "/scm/jeap/repo.git", null, null, "bitbucket", null, "default");

            assertThatExceptionOfType(GitSnapshotException.class).isThrownBy(() -> snapshots.open(repository))
                    .withMessageNotContaining(BITBUCKET_TOKEN);

            // the fetch, then the check whether the remote is empty
            assertThat(authorizations).hasSizeGreaterThanOrEqualTo(2)
                    .containsOnly("Bearer " + BITBUCKET_TOKEN);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aBitbucketToken_isNeverSentToAnotherServer() throws Exception {
        List<String> authorizations = new CopyOnWriteArrayList<>();
        HttpServer server = gitServer(authorizations);
        try {
            String host = "http://localhost:" + server.getAddress().getPort();
            JGitRepositorySnapshots snapshots = snapshots(List.of(),
                    Map.of("bitbucket", bitbucketToken("https://bitbucket.example.org")));
            IndexingProperties.Repository repository = new IndexingProperties.Repository("repo",
                    host + "/scm/jeap/repo.git", null, null, "bitbucket", null, "default");

            assertThatExceptionOfType(GitSnapshotException.class).isThrownBy(() -> snapshots.open(repository))
                    .withMessageContaining("The credentials 'bitbucket' are for https://bitbucket.example.org, not "
                            + "for http://localhost");
            assertThat(authorizations).isEmpty();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aGitHubToken_isOnlyProvidedToItsGitHubServer() throws Exception {
        GitProperties properties = new GitProperties(temp.resolve("work"), java.time.Duration.ofSeconds(30),
                Map.of("github", new GitProperties.Credentials(GitProperties.Type.TOKEN, null, null, null,
                        "x-access-token", "github-secret")));
        GitCredentials credentials = new GitCredentials(properties);
        CredentialItem.Password password = new CredentialItem.Password();

        assertThat(credentials.provider("github", "https://github.com/org/repository.git").get(
                new URIish("https://github.com/org/repository.git"), password)).isTrue();
        assertThat(new String(password.getValue())).isEqualTo("github-secret");
        assertThatIllegalStateException().isThrownBy(() -> credentials.provider(
                        "github", "https://github.com/org/repository.git").get(
                        new URIish("https://evil.example.org/org/repository.git"), new CredentialItem.Password()))
                .withMessage("The credentials 'github' are for https://github.com, not for "
                        + "https://evil.example.org");
    }

    @Test
    void aGitHubToken_acceptsTheConfiguredEnterpriseServer_withNormalizedPortAndApiPath() throws Exception {
        GitProperties properties = new GitProperties(temp.resolve("work"), java.time.Duration.ofSeconds(30),
                Map.of("github", new GitProperties.Credentials(GitProperties.Type.TOKEN, null, null,
                        "https://github.example.org:443/api/v3", "x-access-token", "github-secret")));
        GitCredentials credentials = new GitCredentials(properties);

        assertThat(credentials.provider("github", "https://github.example.org/org/repository.git").get(
                new URIish("https://github.example.org/org/repository.git"), new CredentialItem.Password())).isTrue();
        assertThatIllegalStateException().isThrownBy(() -> credentials.provider(
                        "github", "https://github.example.org/org/repository.git").get(
                new URIish("https://github.example.org:8443/org/repository.git"), new CredentialItem.Password()));
    }

    @Test
    void aGenericToken_withoutApiUrl_isSentAsBasicOnlyToTheConfiguredBitbucketCloneHost() throws Exception {
        List<String> authorizations = new CopyOnWriteArrayList<>();
        HttpServer server = gitServer(authorizations);
        try {
            String host = "http://localhost:" + server.getAddress().getPort();
            GitProperties.Credentials token = new GitProperties.Credentials(GitProperties.Type.TOKEN, null, null,
                    null, "bitbucket-user", "bitbucket-secret");
            JGitRepositorySnapshots snapshots = snapshots(List.of(), Map.of("bitbucket", token));
            IndexingProperties.Repository repository = new IndexingProperties.Repository("repo",
                    host + "/scm/jeap/repo.git", null, null, "bitbucket", null, "default");

            assertThatExceptionOfType(GitSnapshotException.class).isThrownBy(() -> snapshots.open(repository))
                    .withMessageNotContaining("bitbucket-secret");
            assertThat(authorizations).contains("Basic " + java.util.Base64.getEncoder().encodeToString(
                    "bitbucket-user:bitbucket-secret".getBytes(java.nio.charset.StandardCharsets.UTF_8)));

            GitCredentials credentials = new GitCredentials(new GitProperties(temp.resolve("other"),
                    java.time.Duration.ofSeconds(30), Map.of("bitbucket", token)));
            assertThatIllegalStateException().isThrownBy(() -> credentials.provider(
                            "bitbucket", host + "/scm/jeap/repo.git").get(
                            new URIish("https://evil.example.org/scm/jeap/repo.git"),
                            new CredentialItem.Password()))
                    .withMessageContaining("not for https://evil.example.org");
        } finally {
            server.stop(0);
        }
    }

    /** A Git server that records the {@code Authorization} header of every request and finds no repository. */
    private static HttpServer gitServer(List<String> authorizations) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", exchange -> {
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            authorizations.add(authorization == null ? "none" : authorization);
            if (authorization == null) {
                exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"git\"");
                exchange.sendResponseHeaders(401, -1);
            } else {
                exchange.sendResponseHeaders(404, -1);
            }
            exchange.close();
        });
        server.start();
        return server;
    }

    private static GitProperties.Credentials bitbucketToken(String server) {
        return new GitProperties.Credentials(GitProperties.Type.BITBUCKET_TOKEN, null, null, server, null,
                BITBUCKET_TOKEN);
    }

    private JGitRepositorySnapshots snapshots(List<IndexingProperties.Repository> repositories) {
        return snapshots(repositories, Map.of());
    }

    private JGitRepositorySnapshots snapshots(List<IndexingProperties.Repository> repositories,
                                              Map<String, GitProperties.Credentials> credentials) {
        GitProperties properties = new GitProperties(temp.resolve("work"), java.time.Duration.ofSeconds(30),
                credentials);
        return new JGitRepositorySnapshots(properties, new GitCredentials(properties),
                new IndexingProperties(repositories, List.of(), null, null));
    }

    private static IndexingProperties.Repository repository(String uri, String branch) {
        return new IndexingProperties.Repository("repo", uri, branch, null, null, null, "default");
    }

    /** A repository on the local disk, with one commit on {@code main} or none at all. */
    private String repository(String name, boolean withCommit) throws Exception {
        Path directory = temp.resolve(name);
        try (Git git = Git.init().setDirectory(directory.toFile()).setInitialBranch("main").call()) {
            if (withCommit) {
                Files.writeString(directory.resolve("README.md"), "# Filled\n");
                git.add().addFilepattern(".").call();
                PersonIdent author = new PersonIdent("Test", "test@example.ch");
                git.commit().setMessage("first").setAuthor(author).setCommitter(author).call();
            }
        }
        return directory.toUri().toString();
    }
}
