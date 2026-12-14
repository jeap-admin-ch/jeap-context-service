package ch.admin.bit.jeap.context.git;

import org.eclipse.jgit.api.TransportConfigCallback;
import org.eclipse.jgit.errors.UnsupportedCredentialItem;
import org.eclipse.jgit.transport.CredentialItem;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.TransportHttp;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;

import java.net.ProxySelector;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.time.Clock;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The named credentials of {@code jeap.context.git.credentials}, created once at startup and shared by cloning
 * ({@link JGitRepositorySnapshots}) and discovery ({@link GitRepositoryDiscovery}) - so that both use the same
 * GitHub App installation tokens. Credentials without a type, a GitHub App without app id or key, token credentials
 * without a token and Bitbucket tokens without the server they are for fail the startup.
 * <p>
 * A Bitbucket token ({@code bitbucket-token}) is sent as {@code Authorization: Bearer} - to the REST API by the
 * discovery, and to Git as an additional HTTP header ({@link #transportConfig}). It is sent only to the server it is
 * configured for: cloning a repository of another host with it fails.
 */
public class GitCredentials {

    private final Map<String, GitProperties.Credentials> settings;
    private final Map<String, CredentialsProvider> providers = new HashMap<>();
    private final Map<String, URI> tokenServers = new HashMap<>();
    private final Map<String, GitHubAppClient> apps = new HashMap<>();
    private final Map<String, URI> bearerServers = new HashMap<>();
    private final HttpClient httpClient;

    public GitCredentials(GitProperties properties) {
        this(properties, HttpClient.newBuilder().proxy(ProxySelector.getDefault())
                .connectTimeout(GitHubAppClient.REQUEST_TIMEOUT).build(), Clock.systemUTC());
    }

    GitCredentials(GitProperties properties, HttpClient httpClient, Clock clock) {
        this.settings = properties.credentials();
        this.httpClient = httpClient;
        settings.forEach((name, credentials) -> {
            if (credentials.type() == null) {
                throw new IllegalStateException("The credentials '%s' have no type".formatted(name));
            }
            switch (credentials.type()) {
                case GITHUB_APP -> {
                    GitHubAppClient app = new GitHubAppClient(credentials.appId(), credentials.privateKey(),
                            credentials.apiUrl(), httpClient, clock);
                    apps.put(name, app);
                    providers.put(name, new GitHubAppCredentialsProvider(app, name,
                            githubServer(name, credentials.apiUrl())));
                }
                case TOKEN -> {
                    requireToken(name, credentials);
                    providers.put(name, new UsernamePasswordCredentialsProvider(credentials.username(),
                            credentials.token()));
                    if (credentials.apiUrl() != null) {
                        tokenServers.put(name, githubServer(name, credentials.apiUrl()));
                    }
                }
                case BITBUCKET_TOKEN -> {
                    requireToken(name, credentials);
                    bearerServers.put(name, server(name, credentials.apiUrl()));
                }
            }
        });
    }

    private static void requireToken(String name, GitProperties.Credentials credentials) {
        if (credentials.token() == null || credentials.token().isBlank()) {
            throw new IllegalStateException("The credentials '%s' have no token".formatted(name));
        }
    }

    private static URI server(String name, String apiUrl) {
        String problem = "The credentials '%s' of the type bitbucket-token need an api-url: the base URL of the "
                .formatted(name) + "Bitbucket server, e.g. https://bitbucket.example.org, without credentials";
        return parseServer(apiUrl, problem);
    }

    private static URI githubServer(String name, String apiUrl) {
        String problem = "The credentials '%s' need an api-url that identifies their GitHub server: an http(s) URL "
                .formatted(name) + "without credentials";
        URI api = parseServer(apiUrl, problem);
        String host = "api.github.com".equalsIgnoreCase(api.getHost()) ? "github.com" : api.getHost();
        return origin(api, host, problem);
    }

    private static URI cloneServer(String name, String remote) {
        String problem = "The credentials '%s' of the type token need an http(s) repository URI without credentials"
                .formatted(name);
        URI uri = parseServer(remote, problem);
        return origin(uri, uri.getHost(), problem);
    }

    private static URI origin(URI uri, String host, String problem) {
        try {
            return new URI(uri.getScheme(), null, host, uri.getPort(), null, null, null);
        } catch (URISyntaxException e) {
            throw new IllegalStateException(problem, e);
        }
    }

    private static URI parseServer(String apiUrl, String problem) {
        if (apiUrl == null) {
            throw new IllegalStateException(problem);
        }
        try {
            URI server = URI.create(apiUrl);
            if (!"https".equals(server.getScheme()) && !"http".equals(server.getScheme()) || server.getHost() == null
                    || server.getUserInfo() != null) {
                throw new IllegalStateException(problem);
            }
            return server;
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(problem, e);
        }
    }

    /**
     * @param referrer what refers to the credentials, for the message
     * @throws IllegalStateException if no credentials of that name are configured - at startup
     */
    void requireConfigured(String name, String referrer) {
        if (name != null && !settings.containsKey(name)) {
            throw new IllegalStateException("%s refers to the credentials '%s', which are not configured in "
                    .formatted(referrer, name) + "jeap.context.git.credentials");
        }
    }

    /**
     * The provider JGit clones the remote with, bound to the server credentials may be sent to. A generic token with
     * an {@code api-url} is bound to that GitHub server; without one it is bound to this repository's clone server.
     * The latter preserves generic HTTP token support without allowing redirects to receive the token.
     */
    CredentialsProvider provider(String name, String remote) {
        if (name == null) {
            return null;
        }
        CredentialsProvider provider = providers.get(name);
        if (settings.get(name).type() != GitProperties.Type.TOKEN) {
            return provider;
        }
        URI server = tokenServers.get(name);
        return new ServerCredentialsProvider(name, server == null ? cloneServer(name, remote) : server, provider);
    }

    /**
     * What JGit sets on each of its connections to a remote: the {@code Authorization: Bearer} header of a Bitbucket
     * token - only towards the server of the token; any other remote fails. None for other credentials.
     */
    TransportConfigCallback transportConfig(String name) {
        URI server = name == null ? null : bearerServers.get(name);
        if (server == null) {
            return null;
        }
        String token = settings.get(name).token();
        return transport -> {
            URIish remote = transport.getURI();
            if (!(transport instanceof TransportHttp http) || !sameServer(server, remote)) {
                throw new IllegalStateException("The credentials '%s' are for %s, not for %s://%s"
                        .formatted(name, server, remote.getScheme(), remote.getHost()));
            }
            http.setAdditionalHeaders(Map.of("Authorization", "Bearer " + token));
        };
    }

    private static boolean sameServer(URI server, URIish remote) {
        return server.getScheme().equalsIgnoreCase(remote.getScheme())
                && server.getHost().equalsIgnoreCase(remote.getHost())
                && port(server.getScheme(), server.getPort()) == port(remote.getScheme(), remote.getPort());
    }

    static void requireServer(String name, URI server, URIish remote) {
        if (!sameServer(server, remote)) {
            throw new IllegalStateException("The credentials '%s' are for %s, not for %s://%s"
                    .formatted(name, server, remote.getScheme(), remote.getHost()));
        }
    }

    private static int port(String scheme, int port) {
        return port > 0 ? port : "https".equals(scheme.toLowerCase(Locale.ROOT)) ? 443 : 80;
    }

    GitProperties.Credentials settings(String name) {
        return settings.get(name);
    }

    /** The GitHub App of credentials of the type {@code github-app}. */
    GitHubAppClient app(String name) {
        return apps.get(name);
    }

    HttpClient httpClient() {
        return httpClient;
    }

    private static final class ServerCredentialsProvider extends CredentialsProvider {

        private final String name;
        private final URI server;
        private final CredentialsProvider delegate;

        private ServerCredentialsProvider(String name, URI server, CredentialsProvider delegate) {
            this.name = name;
            this.server = server;
            this.delegate = delegate;
        }

        @Override
        public boolean isInteractive() {
            return delegate.isInteractive();
        }

        @Override
        public boolean supports(CredentialItem... items) {
            return delegate.supports(items);
        }

        @Override
        public boolean get(URIish uri, CredentialItem... items) throws UnsupportedCredentialItem {
            requireServer(name, server, uri);
            return delegate.get(uri, items);
        }
    }
}
