package ch.admin.bit.jeap.context.testsupport;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * A stand-in for the REST API of a Bitbucket server: the repositories of the project {@value #PROJECT}, in one page,
 * whose {@code http} clone links are {@code file://} URIs of fixture repositories. Started once per JVM, like the
 * fixtures; a test that changes what it answers restores it ({@link #reset()}).
 */
public final class BitbucketStub {

    public static final String PROJECT = "FIXTURE";
    public static final String SOURCE = "bitbucket:" + PROJECT;

    /**
     * A repository as the stand-in lists it.
     *
     * @param state    {@code AVAILABLE}, or e.g. {@code OFFLINE} for one that cannot be cloned
     */
    public record Listed(String slug, String cloneUrl, String state, boolean archived) {
    }

    private static final List<Listed> repositories = new CopyOnWriteArrayList<>();
    private static final HttpServer server = start();

    private BitbucketStub() {
    }

    public static String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /** Back to the listing of {@link DiscoveryFixtures#LISTED_ON_BITBUCKET}. */
    public static void reset() {
        repositories.clear();
        repositories.addAll(DiscoveryFixtures.LISTED_ON_BITBUCKET);
    }

    /** Lists no repository at all - as for a token that lost its permission on the project. */
    public static void listNothing() {
        repositories.clear();
    }

    public static void remove(String slug) {
        repositories.removeIf(repository -> repository.slug().equals(slug));
    }

    private static HttpServer start() {
        try {
            HttpServer started = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            started.createContext("/rest/api/latest/projects/" + PROJECT + "/repos", BitbucketStub::repositories);
            started.start();
            reset();
            return started;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void repositories(HttpExchange exchange) throws IOException {
        String values = repositories.stream().map(repository -> """
                {"slug": "%1$s", "name": "%1$s", "scmId": "git", "state": "%2$s", "archived": %3$s,
                 "project": {"key": "%4$s"}, "public": true,
                 "links": {"clone": [{"href": "ssh://git@localhost:7999/fixture/%1$s.git", "name": "ssh"},
                                     {"href": "%5$s", "name": "http"}]}}""".formatted(repository.slug(),
                repository.state(), repository.archived(), PROJECT, repository.cloneUrl()))
                .collect(Collectors.joining(","));
        byte[] bytes = """
                {"size": %d, "limit": 1000, "isLastPage": true, "start": 0, "values": [%s]}"""
                .formatted(repositories.size(), values).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
