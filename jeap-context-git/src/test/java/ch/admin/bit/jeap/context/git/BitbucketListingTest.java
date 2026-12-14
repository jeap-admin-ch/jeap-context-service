package ch.admin.bit.jeap.context.git;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.DiscoveredRepository;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.DiscoveryException;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.Found;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.Unavailable;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * Listing the repositories of a Bitbucket project against a local stand-in for the REST API of a Bitbucket server:
 * with a token and anonymously, over several pages, which repositories cannot be cloned, and what makes a listing fail
 * as a whole.
 */
class BitbucketListingTest {

    private static final String TOKEN = "bitbucket-project-token";
    /** The server runs below a context path, as Bitbucket servers may. */
    private static final String CONTEXT = "/bitbucket";
    private static final String REPOS = CONTEXT + "/rest/api/latest/projects/JEAP/repos";
    private static final Pattern START = Pattern.compile("start=(\\d+)");

    private HttpServer server;
    private String base;
    private final List<Request> requests = new ArrayList<>();
    /** The answer of each page, by its {@code start}; a missing page answers 500. */
    private final Map<Integer, Page> pages = new HashMap<>();

    private record Request(String pathAndQuery, String authorization) {
    }

    private record Page(int status, String body) {
    }

    @BeforeEach
    void startBitbucket() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        base = "http://localhost:" + server.getAddress().getPort();
        server.createContext(REPOS, this::page);
        server.start();
    }

    @AfterEach
    void stopBitbucket() {
        server.stop(0);
    }

    @Test
    void withABitbucketToken_listsAllPages_withTheTokenAsBearer() {
        pages.put(0, page(false, 2, repository("jeap-messaging", false, false),
                repository("jeap-old", true, false)));
        pages.put(2, page(true, null, repository("jeap-fork", false, true)));

        Found found = discovery(tokenCredentials()).list(source("bitbucket", null));

        assertThat(found.repositories()).containsExactly(
                new DiscoveredRepository("jeap-messaging", "https://bitbucket.example.org/scm/jeap/jeap-messaging.git",
                        null, false, false),
                new DiscoveredRepository("jeap-old", "https://bitbucket.example.org/scm/jeap/jeap-old.git", null,
                        true, false),
                new DiscoveredRepository("jeap-fork", "https://bitbucket.example.org/scm/jeap/jeap-fork.git", null,
                        false, true));
        assertThat(found.unavailable()).isEmpty();
        assertThat(requests).extracting(Request::pathAndQuery).containsExactly(
                REPOS + "?start=0&limit=1000",
                REPOS + "?start=2&limit=1000");
        assertThat(requests).extracting(Request::authorization).containsOnly("Bearer " + TOKEN);
    }

    @Test
    void withoutCredentials_listsAnonymously_onTheServerOfTheSource() {
        pages.put(0, page(true, null, repository("jeap-messaging", false, false)));

        Found found = discovery(noCredentials()).list(source(null, base + CONTEXT));

        assertThat(found.repositories()).extracting(DiscoveredRepository::name).containsExactly("jeap-messaging");
        assertThat(requests).extracting(Request::authorization).containsOnlyNulls();
    }

    @Test
    void theUserNameOfAnAuthenticatedCloneLink_isLeftOut() {
        pages.put(0, page(true, null, """
                {"slug": "jeap-messaging", "scmId": "git", "state": "AVAILABLE", "archived": false,
                 "links": {"clone": [
                   {"href": "ssh://git@bitbucket.example.org:7999/jeap/jeap-messaging.git", "name": "ssh"},
                   {"href": "https://project_1234_bot@bitbucket.example.org/scm/jeap/jeap-messaging.git",
                    "name": "http"}]}}"""));

        assertThat(discovery(tokenCredentials()).list(source("bitbucket", null)).repositories())
                .extracting(DiscoveredRepository::cloneUri)
                .containsExactly("https://bitbucket.example.org/scm/jeap/jeap-messaging.git");
    }

    @Test
    void repositoriesThatCannotBeCloned_areReportedAsUnavailable() {
        pages.put(0, page(true, null,
                repository("jeap-messaging", false, false),
                """
                        {"slug": "jeap-hg", "scmId": "hg", "state": "AVAILABLE",
                         "links": {"clone": [
                           {"href": "https://bitbucket.example.org/scm/jeap/jeap-hg", "name": "http"}]}}""",
                """
                        {"slug": "jeap-new", "scmId": "git", "state": "INITIALISING",
                         "links": {"clone": [
                           {"href": "https://bitbucket.example.org/scm/jeap/jeap-new.git", "name": "http"}]}}""",
                """
                        {"slug": "jeap-ssh-only", "scmId": "git", "state": "AVAILABLE",
                         "links": {"clone": [
                           {"href": "ssh://git@bitbucket.example.org:7999/jeap/x.git", "name": "ssh"}]}}"""));

        Found found = discovery(tokenCredentials()).list(source("bitbucket", null));

        assertThat(found.repositories()).extracting(DiscoveredRepository::name).containsExactly("jeap-messaging");
        assertThat(found.unavailable()).containsExactly(
                new Unavailable("jeap-hg", "it is a hg repository, not Git"),
                new Unavailable("jeap-new", "its state is INITIALISING, not AVAILABLE"),
                new Unavailable("jeap-ssh-only", "it has no clone link over HTTP"));
    }

    @Test
    void anUnknownProject_failsTheListing_ratherThanBeingEmpty() {
        pages.put(0, new Page(404, "{\"errors\": [{\"message\": \"Project JEAP does not exist.\"}]}"));

        assertThatExceptionOfType(DiscoveryException.class)
                .isThrownBy(() -> discovery(tokenCredentials()).list(source("bitbucket", null)))
                .withMessage("Bitbucket answered 404 to %s (page 1)".formatted(REPOS))
                .withMessageNotContaining(TOKEN);
    }

    @Test
    void anHttpErrorOnALaterPage_failsTheWholeListing() {
        pages.put(0, page(false, 1, repository("jeap-messaging", false, false)));
        pages.put(1, new Page(401, "{\"errors\": []}"));

        assertThatExceptionOfType(DiscoveryException.class)
                .isThrownBy(() -> discovery(tokenCredentials()).list(source("bitbucket", null)))
                .withMessage("Bitbucket answered 401 to %s (page 2)".formatted(REPOS));
    }

    @Test
    void aNextPageStartThatDoesNotAdvance_failsTheListing() {
        pages.put(0, page(false, 1, repository("jeap-a", false, false)));
        pages.put(1, page(false, 1, repository("jeap-b", false, false)));

        assertThatExceptionOfType(DiscoveryException.class)
                .isThrownBy(() -> discovery(tokenCredentials()).list(source("bitbucket", null)))
                .withMessage("Bitbucket answered %s (page 2) with neither the last page nor a next page after it"
                        .formatted(REPOS));
        assertThat(requests).hasSize(2);
    }

    @Test
    void aPageWithoutValues_failsTheListing() {
        pages.put(0, new Page(200, "{\"isLastPage\": true}"));

        assertThatExceptionOfType(DiscoveryException.class)
                .isThrownBy(() -> discovery(tokenCredentials()).list(source("bitbucket", null)))
                .withMessage("Bitbucket answered %s (page 1) with no list of repositories".formatted(REPOS));
    }

    @Test
    void aProjectWithGitHubCredentials_failsTheStartup() {
        GitCredentials gitHubToken = credentials(new GitProperties.Credentials(GitProperties.Type.TOKEN, null, null,
                null, null, "github_pat"));

        assertThatIllegalStateException()
                .isThrownBy(() -> new GitRepositoryDiscovery(gitHubToken, properties(source("bitbucket", null))))
                .withMessageStartingWith("The source 'bitbucket:JEAP' refers to the credentials 'bitbucket' of the "
                        + "type token");
    }

    @Test
    void aProjectWithAnotherServerThanItsCredentials_failsTheStartup() {
        assertThatIllegalStateException()
                .isThrownBy(() -> new GitRepositoryDiscovery(tokenCredentials(),
                        properties(source("bitbucket", "https://other.example.org"))))
                .withMessage("The source 'bitbucket:JEAP' has the credentials 'bitbucket': its server is the api-url "
                        + "of the credentials (%s), not https://other.example.org".formatted(base + CONTEXT));
    }

    @Test
    void aBitbucketTokenWithoutServerOrToken_failsTheStartup() {
        assertThatIllegalStateException()
                .isThrownBy(() -> credentials(new GitProperties.Credentials(GitProperties.Type.BITBUCKET_TOKEN, null,
                        null, null, null, TOKEN)))
                .withMessageStartingWith("The credentials 'bitbucket' of the type bitbucket-token need an api-url");
        assertThatIllegalStateException()
                .isThrownBy(() -> credentials(new GitProperties.Credentials(GitProperties.Type.BITBUCKET_TOKEN, null,
                        null, "https://bitbucket.example.org", null, " ")))
                .withMessage("The credentials 'bitbucket' have no token");
    }

    /** A page of the listing, {@code nextPageStart} given unless it is the last. */
    private static Page page(boolean last, Integer nextPageStart, String... repositories) {
        return new Page(200, "{\"size\": %d, \"limit\": 1000, \"isLastPage\": %s%s, \"values\": [%s]}".formatted(
                repositories.length, last, nextPageStart == null ? "" : ", \"nextPageStart\": " + nextPageStart,
                String.join(",", repositories)));
    }

    /** A repository as Bitbucket Data Center lists it; a fork has an {@code origin}. */
    private static String repository(String slug, boolean archived, boolean fork) {
        return """
                {"slug": "%1$s", "name": "%1$s", "scmId": "git", "state": "AVAILABLE", "statusMessage": "Available",
                 "forkable": true, "public": false, "archived": %2$s,%3$s
                 "project": {"key": "JEAP"},
                 "links": {"clone": [
                   {"href": "ssh://git@bitbucket.example.org:7999/jeap/%1$s.git", "name": "ssh"},
                   {"href": "https://bitbucket.example.org/scm/jeap/%1$s.git", "name": "http"}],
                  "self": [{"href": "https://bitbucket.example.org/projects/JEAP/repos/%1$s/browse"}]}}"""
                .formatted(slug, archived, fork ? " \"origin\": {\"slug\": \"upstream\"}," : "");
    }

    private void page(HttpExchange exchange) throws IOException {
        String query = exchange.getRequestURI().getRawQuery();
        synchronized (this) {
            requests.add(new Request(exchange.getRequestURI().getPath() + (query == null ? "" : "?" + query),
                    exchange.getRequestHeaders().getFirst("Authorization")));
        }
        Matcher start = START.matcher(query == null ? "" : query);
        Page page = pages.get(start.find() ? Integer.parseInt(start.group(1)) : 0);
        if (page == null) {
            page = new Page(500, "{}");
        }
        byte[] bytes = page.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(page.status(), bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static GitRepositoryDiscovery discovery(GitCredentials credentials) {
        return new GitRepositoryDiscovery(credentials, properties());
    }

    private static IndexingProperties properties(IndexingProperties.Source... sources) {
        return new IndexingProperties(List.of(), List.of(sources), null, null);
    }

    private static IndexingProperties.Source source(String credentials, String apiUrl) {
        return new IndexingProperties.Source(null, "JEAP", credentials, apiUrl, null, null, false, false, null, null,
                null, "default");
    }

    private GitCredentials tokenCredentials() {
        return credentials(new GitProperties.Credentials(GitProperties.Type.BITBUCKET_TOKEN, null, null,
                base + CONTEXT, null, TOKEN));
    }

    private static GitCredentials noCredentials() {
        return new GitCredentials(new GitProperties(null, null, Map.of()), HttpClient.newHttpClient(),
                Clock.systemUTC());
    }

    private static GitCredentials credentials(GitProperties.Credentials credentials) {
        return new GitCredentials(new GitProperties(null, null, Map.of("bitbucket", credentials)),
                HttpClient.newHttpClient(), Clock.systemUTC());
    }
}
