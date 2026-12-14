package ch.admin.bit.jeap.context.git;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.DiscoveredRepository;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.Found;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.Unavailable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;

/**
 * Lists the repositories of a project of a Bitbucket server (Data Center) through its REST API,
 * {@code GET {server}/rest/api/latest/projects/{key}/repos}, page by page: {@code start} is the
 * {@code nextPageStart} of the previous page, until a page says {@code isLastPage}.
 * <ul>
 *     <li>With credentials of the type {@code bitbucket-token}: the token as {@code Authorization: Bearer}, on the
 *     server of the credentials. A project HTTP access token with the permission "Project read" sees every
 *     repository of its project.</li>
 *     <li>Without credentials: unauthenticated, on the {@code api-url} of the source - what anonymous users may
 *     see.</li>
 * </ul>
 * A repository's name is its slug (stable, URL-safe, unique in the project); it is cloned over HTTP(S), from the
 * {@code http} clone link, at the remote's {@code HEAD} (the listing names no default branch). A repository that is not
 * Git, not {@code AVAILABLE} or without an {@code http} clone link cannot be cloned: it is reported as unavailable.
 * <p>
 * A listing that fails at any page - an answer other than 200 (a project that does not exist or that the token may not
 * see answers 404), a page without {@code values}, a {@code nextPageStart} that does not advance, a timeout - fails as
 * a whole. Tokens are never part of a message.
 */
final class BitbucketListing {

    /** The most Bitbucket returns in one page; larger values are capped by the server. */
    static final int PAGE_SIZE = 1000;
    /** At 1000 repositories a page, 100,000 repositories per project. */
    static final int MAX_PAGES = 100;

    private final GitCredentials credentials;
    private final HttpClient httpClient;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    BitbucketListing(GitCredentials credentials) {
        this.credentials = credentials;
        this.httpClient = credentials.httpClient();
    }

    Found list(IndexingProperties.Source source) throws IOException, InterruptedException {
        String server;
        String token;
        if (source.credentials() == null) {
            server = source.apiUrl();
            token = null;
        } else {
            GitProperties.Credentials settings = credentials.settings(source.credentials());
            server = settings.apiUrl();
            token = settings.token();
        }
        String repos = "rest/api/latest/projects/" + GitHubAppClient.segment(source.bitbucketProject()) + "/repos";
        URI base = GitHubAppClient.apiBase(server);
        List<DiscoveredRepository> repositories = new ArrayList<>();
        List<Unavailable> unavailable = new ArrayList<>();
        int start = 0;
        for (int page = 1; ; page++) {
            if (page > MAX_PAGES) {
                throw new IOException("the listing has more than %d pages".formatted(MAX_PAGES));
            }
            URI uri = base.resolve(repos + "?start=" + start + "&limit=" + PAGE_SIZE);
            HttpRequest.Builder request = HttpRequest.newBuilder(uri).GET()
                    .header("Accept", "application/json")
                    .timeout(GitHubAppClient.REQUEST_TIMEOUT);
            if (token != null) {
                request.header("Authorization", "Bearer " + token);
            }
            HttpResponse<String> response = httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IOException("Bitbucket answered %d to %s (page %d)".formatted(response.statusCode(),
                        uri.getPath(), page));
            }
            JsonNode body = jsonMapper.readTree(response.body());
            JsonNode values = body.get("values");
            if (values == null || !values.isArray()) {
                throw new IOException("Bitbucket answered %s (page %d) with no list of repositories"
                        .formatted(uri.getPath(), page));
            }
            for (JsonNode repository : values) {
                add(repository, repositories, unavailable);
            }
            JsonNode lastPage = body.get("isLastPage");
            if (lastPage != null && lastPage.asBoolean()) {
                return new Found(repositories, unavailable);
            }
            JsonNode next = body.get("nextPageStart");
            if (next == null || !next.isIntegralNumber() || next.asInt() <= start) {
                throw new IOException("Bitbucket answered %s (page %d) with neither the last page nor a next page "
                        .formatted(uri.getPath(), page) + "after it");
            }
            start = next.asInt();
        }
    }

    private static void add(JsonNode repository, List<DiscoveredRepository> repositories,
                            List<Unavailable> unavailable) throws IOException {
        String slug = text(repository, "slug");
        if (slug == null || slug.isBlank()) {
            throw new IOException("Bitbucket listed a repository without slug");
        }
        String scm = text(repository, "scmId");
        String state = text(repository, "state");
        String cloneUri = httpCloneLink(repository);
        if (scm != null && !"git".equals(scm)) {
            unavailable.add(new Unavailable(slug, "it is a %s repository, not Git".formatted(scm)));
        } else if (state != null && !"AVAILABLE".equals(state)) {
            unavailable.add(new Unavailable(slug, "its state is %s, not AVAILABLE".formatted(state)));
        } else if (cloneUri == null) {
            unavailable.add(new Unavailable(slug, "it has no clone link over HTTP"));
        } else {
            JsonNode origin = repository.get("origin");
            JsonNode archived = repository.get("archived");
            repositories.add(new DiscoveredRepository(slug, cloneUri, null, archived != null && archived.asBoolean(),
                    origin != null && !origin.isNull()));
        }
    }

    /**
     * The {@code http} clone link, without the user name Bitbucket puts into it for an authenticated caller
     * ({@code https://user@bitbucket.example.org/scm/...}): the clone URI of a repository carries no credentials.
     */
    private static String httpCloneLink(JsonNode repository) {
        JsonNode links = repository.get("links");
        JsonNode clone = links == null ? null : links.get("clone");
        if (clone == null || !clone.isArray()) {
            return null;
        }
        for (JsonNode link : clone) {
            String href = text(link, "href");
            if ("http".equals(text(link, "name")) && href != null && !href.isBlank()) {
                URI uri = URI.create(href);
                return uri.getRawUserInfo() == null ? href
                        : href.replaceFirst("//" + java.util.regex.Pattern.quote(uri.getRawUserInfo()) + "@", "//");
            }
        }
        return null;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }
}
