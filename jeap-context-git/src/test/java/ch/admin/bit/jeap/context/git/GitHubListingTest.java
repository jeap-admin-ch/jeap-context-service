package ch.admin.bit.jeap.context.git;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.DiscoveredRepository;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.DiscoveryException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.eclipse.jgit.transport.CredentialItem;
import org.eclipse.jgit.transport.URIish;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * Listing the repositories of an organisation against a local stand-in for the GitHub API: as a GitHub App, with a
 * token and unauthenticated, over several pages, and what makes a listing fail as a whole.
 */
class GitHubListingTest {

    private static final String PEM = pem();
    private static final String INSTALLATION_TOKEN = "ghs_installation_token";
    private static final String ACCESS_TOKEN = "github_pat_secret";
    /** The page parameter, not {@code per_page}. */
    private static final java.util.regex.Pattern PAGE = java.util.regex.Pattern.compile("&page=(\\d+)");

    private HttpServer server;
    private String base;
    private final List<Request> requests = new ArrayList<>();
    private final List<String> tokenRequests = new ArrayList<>();
    /** The answer of each page of a listing, by page number; a missing page answers 500. */
    private final Map<Integer, Page> pages = new HashMap<>();

    private record Request(String method, String pathAndQuery, String authorization) {
    }

    private record Page(int status, String body, Map<String, String> headers) {
    }

    @BeforeEach
    void startGitHub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        base = "http://localhost:" + server.getAddress().getPort();
        server.createContext("/orgs/Example-Services/installation", exchange -> {
            record(exchange);
            respond(exchange, 200, "{\"id\": 4711}", Map.of());
        });
        server.createContext("/repos/Example-Services/shop-portal/installation", exchange -> {
            record(exchange);
            respond(exchange, 200, "{\"id\": 4711}", Map.of());
        });
        server.createContext("/app/installations/4711/access_tokens", exchange -> {
            record(exchange);
            synchronized (this) {
                tokenRequests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            }
            respond(exchange, 201, "{\"token\": \"%s\", \"expires_at\": \"2026-11-05T13:00:00Z\"}"
                    .formatted(INSTALLATION_TOKEN), Map.of());
        });
        server.createContext("/installation/repositories", this::page);
        server.createContext("/orgs/Example-Services/repos", this::page);
        server.start();
    }

    @AfterEach
    void stopGitHub() {
        server.stop(0);
    }

    @Test
    void asGitHubApp_listsTheRepositoriesOfTheInstallation_overAllPages() {
        installationPages(5, 2);

        List<DiscoveredRepository> found = discovery(appCredentials()).list(source("app", null));

        assertThat(found).extracting(DiscoveredRepository::name)
                .containsExactly("shop-0", "shop-1", "shop-2", "shop-3", "shop-4");
        assertThat(found.getFirst()).isEqualTo(new DiscoveredRepository("shop-0",
                "https://github.com/Example-Services/shop-0.git", "main", false, false));
        assertThat(found.get(1).archived()).isTrue();
        assertThat(found.get(2).fork()).isTrue();
        assertThat(requests).extracting(Request::pathAndQuery).containsExactly(
                "/orgs/Example-Services/installation",
                "/app/installations/4711/access_tokens",
                "/installation/repositories?per_page=100",
                "/installation/repositories?per_page=100&page=2",
                "/installation/repositories?per_page=100&page=3");
        // the installation is looked up with the app's JWT, the repositories listed with the installation token
        assertThat(requests.getFirst().authorization()).startsWith("Bearer ey");
        assertThat(requests.subList(2, 5)).extracting(Request::authorization)
                .containsOnly("Bearer " + INSTALLATION_TOKEN);
    }

    @Test
    void asGitHubApp_theTokenIsRequestedWithReadAccessToContentsOnly() {
        installationPages(1, 1);

        discovery(appCredentials()).list(source("app", null));

        assertThat(tokenRequests).containsExactly(GitHubAppClient.TOKEN_REQUEST);
    }

    @Test
    void discoveryAndCloning_shareTheInstallationToken() throws Exception {
        installationPages(1, 1);
        GitCredentials credentials = appCredentials();

        discovery(credentials).list(source("app", null));
        CredentialItem.Password password = new CredentialItem.Password();
        assertThat(credentials.provider("app", base + "/Example-Services/shop-portal.git").get(
                new URIish(base + "/Example-Services/shop-portal.git"),
                password)).isTrue();

        assertThat(new String(password.getValue())).isEqualTo(INSTALLATION_TOKEN);
        assertThat(requests).filteredOn(request -> request.method().equals("POST")).hasSize(1);
    }

    @Test
    void asGitHubApp_keepsOnlyTheRepositoriesOfTheOrganisation() {
        pages.put(1, new Page(200, """
                {"total_count": 2, "repositories": [%s, %s]}""".formatted(repository("shop-portal", "Example-Services", 0),
                repository("elsewhere", "Example-Other", 0)), Map.of()));

        assertThat(discovery(appCredentials()).list(source("app", null))).extracting(DiscoveredRepository::name)
                .containsExactly("shop-portal");
    }

    @Test
    void anHttpErrorOnALaterPage_failsTheWholeListing_withoutTheToken() {
        installationPages(5, 2);
        pages.put(2, new Page(502, "{\"message\": \"Bad Gateway\"}", Map.of()));

        assertThatExceptionOfType(DiscoveryException.class)
                .isThrownBy(() -> discovery(appCredentials()).list(source("app", null)))
                .withMessage("GitHub answered 502 to /installation/repositories (page 2)")
                .withMessageNotContaining(INSTALLATION_TOKEN);
    }

    @Test
    void fewerRepositoriesThanReported_failTheListing() {
        installationPages(5, 2);
        pages.put(3, new Page(200, "{\"total_count\": 5, \"repositories\": []}", Map.of()));

        assertThatExceptionOfType(DiscoveryException.class)
                .isThrownBy(() -> discovery(appCredentials()).list(source("app", null)))
                .withMessageEndingWith("GitHub listed 4 of the 5 repositories it reported");
    }

    @Test
    void aNextPageOnAnotherHost_isNotFollowed() {
        pages.put(1, new Page(200, "[%s]".formatted(repository("shop-0", "Example-Services", 0)),
                Map.of("Link", "<https://evil.example.org/orgs/Example-Services/repos?page=2>; rel=\"next\"")));

        assertThatExceptionOfType(DiscoveryException.class)
                .isThrownBy(() -> discovery(tokenCredentials()).list(source("token", null)))
                .withMessageEndingWith("GitHub linked the next page on another host than the API: evil.example.org");
        assertThat(requests).hasSize(1);
    }

    @Test
    void withAToken_listsAllRepositoriesOfTheOrganisation_withTheToken() {
        organisationPages(3, 2);

        List<DiscoveredRepository> found = discovery(tokenCredentials()).list(source("token", null));

        assertThat(found).hasSize(3);
        assertThat(requests).extracting(Request::pathAndQuery).containsExactly(
                "/orgs/Example-Services/repos?per_page=100&type=all",
                "/orgs/Example-Services/repos?per_page=100&type=all&page=2");
        assertThat(requests).extracting(Request::authorization).containsOnly("Bearer " + ACCESS_TOKEN);
    }

    @Test
    void withoutCredentials_listsThePublicRepositories_unauthenticated() {
        organisationPages(2, 1);

        List<DiscoveredRepository> found = discovery(noCredentials()).list(source(null, base));

        assertThat(found).extracting(DiscoveredRepository::name).containsExactly("shop-0", "shop-1");
        assertThat(requests).extracting(Request::pathAndQuery).containsExactly(
                "/orgs/Example-Services/repos?per_page=100&type=public",
                "/orgs/Example-Services/repos?per_page=100&type=public&page=2");
        assertThat(requests).extracting(Request::authorization).containsOnlyNulls();
    }

    @Test
    void anExhaustedRateLimit_isNamed() {
        pages.put(1, new Page(403, "{\"message\": \"API rate limit exceeded\"}",
                Map.of("X-RateLimit-Remaining", "0", "X-RateLimit-Reset", "1793880000")));

        assertThatExceptionOfType(DiscoveryException.class)
                .isThrownBy(() -> discovery(noCredentials()).list(source(null, base)))
                .withMessageEndingWith("(page 1): the rate limit is exhausted, until "
                        + Instant.ofEpochSecond(1793880000));
    }

    @Test
    void aSourceReferringToUnknownCredentials_failsTheStartup() {
        assertThatIllegalStateException()
                .isThrownBy(() -> new GitRepositoryDiscovery(noCredentials(), properties(source("missing", null))))
                .withMessage("The source 'github:Example-Services' refers to the credentials 'missing', which are not "
                        + "configured in jeap.context.git.credentials");
    }

    @Test
    void aSourceWithCredentialsAndAnApiUrlOfItsOwn_failsTheStartup() {
        assertThatIllegalStateException()
                .isThrownBy(() -> new GitRepositoryDiscovery(tokenCredentials(),
                        properties(source("token", "https://github.example.org/api/v3"))))
                .withMessageContaining("its server is the api-url of the credentials");
    }

    @Test
    void aSourceWithCredentialsAndTheirApiUrl_isAccepted() {
        organisationPages(1, 1);

        assertThat(new GitRepositoryDiscovery(tokenCredentials(), properties(source("token", base + "/")))
                .list(source("token", base + "/")).repositories()).hasSize(1);
    }

    @Test
    void anOrganisationWithABitbucketToken_failsTheStartup() {
        GitCredentials bitbucket = credentials("bitbucket", new GitProperties.Credentials(
                GitProperties.Type.BITBUCKET_TOKEN, null, null, base, null, "bitbucket-secret"));

        assertThatIllegalStateException()
                .isThrownBy(() -> new GitRepositoryDiscovery(bitbucket, properties(source("bitbucket", null))))
                .withMessage("The source 'github:Example-Services' refers to the credentials 'bitbucket' of the type "
                        + "bitbucket-token: a GitHub organisation is listed with credentials of the type github-app "
                        + "or token, a Bitbucket project with bitbucket-token");
    }

    /** The repositories of the installation, {@code perPage} a page, numbered from 0. */
    private void installationPages(int repositories, int perPage) {
        int count = (repositories + perPage - 1) / perPage;
        for (int page = 1; page <= count; page++) {
            String list = IntStream.range((page - 1) * perPage, Math.min(page * perPage, repositories))
                    .mapToObj(i -> repository("shop-" + i, "Example-Services", i)).collect(Collectors.joining(","));
            pages.put(page, new Page(200, "{\"total_count\": %d, \"repositories\": [%s]}".formatted(repositories,
                    list), links("/installation/repositories?per_page=100", page, count)));
        }
    }

    /** The repositories of the organisation as {@code /orgs/{org}/repos} lists them: a plain array. */
    private void organisationPages(int repositories, int perPage) {
        int count = (repositories + perPage - 1) / perPage;
        for (int page = 1; page <= count; page++) {
            String list = IntStream.range((page - 1) * perPage, Math.min(page * perPage, repositories))
                    .mapToObj(i -> repository("shop-" + i, "Example-Services", 0)).collect(Collectors.joining(","));
            pages.put(page, new Page(200, "[" + list + "]", Map.of()));
        }
        // the stand-in links to the next page of the query that was asked, whatever its type
        nextPageOfRequest = count;
    }

    /** The pages of a listing whose next page is linked from the query asked. */
    private int nextPageOfRequest;

    private Map<String, String> links(String first, int page, int count) {
        if (page >= count) {
            return Map.of();
        }
        return Map.of("Link", "<%s%s&page=%d>; rel=\"next\", <%s%s&page=%d>; rel=\"last\""
                .formatted(base, first, page + 1, base, first, count));
    }

    /** {@code i % 3}: 1 archived, 2 a fork. */
    private static String repository(String name, String owner, int i) {
        return """
                {"name": "%1$s", "clone_url": "https://github.com/%2$s/%1$s.git", "default_branch": "main",
                 "archived": %3$s, "fork": %4$s, "owner": {"login": "%2$s"}, "private": true}"""
                .formatted(name, owner, i % 3 == 1, i % 3 == 2);
    }

    private void page(HttpExchange exchange) throws IOException {
        record(exchange);
        String query = exchange.getRequestURI().getRawQuery();
        java.util.regex.Matcher pageParameter = PAGE.matcher(query == null ? "" : query);
        int number = pageParameter.find() ? Integer.parseInt(pageParameter.group(1)) : 1;
        Page page = pages.get(number);
        if (page == null) {
            respond(exchange, 500, "{}", Map.of());
            return;
        }
        Map<String, String> headers = new HashMap<>(page.headers());
        if (nextPageOfRequest > number && !headers.containsKey("Link")) {
            String path = exchange.getRequestURI().getPath() + "?" + PAGE.matcher(query).replaceAll("");
            headers.put("Link", "<%s%s&page=%d>; rel=\"next\"".formatted(base, path, number + 1));
        }
        respond(exchange, page.status(), page.body(), headers);
    }

    private synchronized void record(HttpExchange exchange) {
        String query = exchange.getRequestURI().getRawQuery();
        requests.add(new Request(exchange.getRequestMethod(),
                exchange.getRequestURI().getPath() + (query == null ? "" : "?" + query),
                exchange.getRequestHeaders().getFirst("Authorization")));
    }

    private static void respond(HttpExchange exchange, int status, String body, Map<String, String> headers)
            throws IOException {
        headers.forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    /** The listing of a source, as the discovery reports it. */
    private interface Lister {
        List<DiscoveredRepository> list(IndexingProperties.Source source);
    }

    private Lister discovery(GitCredentials credentials) {
        GitRepositoryDiscovery discovery = new GitRepositoryDiscovery(credentials, properties());
        return source -> discovery.list(source).repositories();
    }

    private static IndexingProperties properties(IndexingProperties.Source... sources) {
        return new IndexingProperties(List.of(), List.of(sources), null, null);
    }

    private static IndexingProperties.Source source(String credentials, String apiUrl) {
        return new IndexingProperties.Source("Example-Services", null, credentials, apiUrl, null, null, false, false, null,
                null, null, "default");
    }

    private GitCredentials appCredentials() {
        return credentials("app", new GitProperties.Credentials(GitProperties.Type.GITHUB_APP, "123456", PEM, base,
                null, null));
    }

    private GitCredentials tokenCredentials() {
        return credentials("token", new GitProperties.Credentials(GitProperties.Type.TOKEN, null, null, base,
                "x-access-token", ACCESS_TOKEN));
    }

    private GitCredentials noCredentials() {
        return new GitCredentials(new GitProperties(null, null, Map.of()), HttpClient.newHttpClient(),
                Clock.systemUTC());
    }

    private static GitCredentials credentials(String name, GitProperties.Credentials credentials) {
        return new GitCredentials(new GitProperties(null, null, Map.of(name, credentials)), HttpClient.newHttpClient(),
                Clock.fixed(Instant.parse("2026-11-05T12:00:00Z"), ZoneOffset.UTC));
    }

    private static String pem() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(
                    generator.generateKeyPair().getPrivate().getEncoded()) + "\n-----END PRIVATE KEY-----\n";
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
