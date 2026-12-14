package ch.admin.bit.jeap.context.git;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery;
import tools.jackson.core.JacksonException;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * Lists the repositories of a source through the API of its server: a GitHub organisation through the GitHub API
 * ({@link GitHubListing}), a Bitbucket project through the REST API of the Bitbucket server ({@link BitbucketListing}).
 * Both share the HTTP client of the credentials - with the JVM's proxy settings and timeouts -, fail a listing as a
 * whole when any page of it fails ({@link DiscoveryException}), and never put a token into a message.
 * <p>
 * Checked at startup: a source refers only to configured credentials of a type that fits it - {@code github-app} or
 * {@code token} for a GitHub organisation, {@code bitbucket-token} for a Bitbucket project -, and a source with
 * credentials sets no {@code api-url} other than theirs: the server is the one of the credentials.
 */
public class GitRepositoryDiscovery implements RepositoryDiscovery {

    private static final Set<GitProperties.Type> GITHUB_TYPES =
            EnumSet.of(GitProperties.Type.GITHUB_APP, GitProperties.Type.TOKEN);
    private static final Set<GitProperties.Type> BITBUCKET_TYPES = EnumSet.of(GitProperties.Type.BITBUCKET_TOKEN);

    private final GitHubListing gitHub;
    private final BitbucketListing bitbucket;

    /**
     * @throws IllegalStateException if a source refers to credentials that are not configured or do not fit it, or
     *                               sets an {@code api-url} other than the one of its credentials - at startup
     */
    public GitRepositoryDiscovery(GitCredentials credentials, IndexingProperties indexing) {
        this.gitHub = new GitHubListing(credentials);
        this.bitbucket = new BitbucketListing(credentials);
        for (IndexingProperties.Source source : indexing.sources()) {
            credentials.requireConfigured(source.credentials(), "The source '%s'".formatted(source.key()));
            if (source.credentials() == null) {
                continue;
            }
            GitProperties.Credentials settings = credentials.settings(source.credentials());
            boolean gitHubSource = source.kind() == IndexingProperties.Source.Kind.GITHUB;
            if (!(gitHubSource ? GITHUB_TYPES : BITBUCKET_TYPES).contains(settings.type())) {
                throw new IllegalStateException(("The source '%s' refers to the credentials '%s' of the type %s: a "
                        + "GitHub organisation is listed with credentials of the type github-app or token, a "
                        + "Bitbucket project with bitbucket-token").formatted(source.key(), source.credentials(),
                        typeName(settings.type())));
            }
            if (source.apiUrl() != null && settings.apiUrl() != null && !GitHubAppClient.apiBase(source.apiUrl())
                    .equals(GitHubAppClient.apiBase(settings.apiUrl()))) {
                throw new IllegalStateException(("The source '%s' has the credentials '%s': its server is the api-url "
                        + "of the credentials (%s), not %s").formatted(source.key(), source.credentials(),
                        settings.apiUrl(), source.apiUrl()));
            }
        }
    }

    @Override
    public Found list(IndexingProperties.Source source) {
        try {
            return switch (source.kind()) {
                case GITHUB -> Found.of(gitHub.list(source));
                case BITBUCKET -> bitbucket.list(source);
            };
        } catch (IOException | GeneralSecurityException | JacksonException e) {
            throw new DiscoveryException(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DiscoveryException("The listing was interrupted", e);
        }
    }

    private static String typeName(GitProperties.Type type) {
        return type.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
}
