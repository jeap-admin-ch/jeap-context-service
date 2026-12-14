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
 * A stand-in for the GitHub API: the public repositories of the organisation {@value #ORGANISATION}, whose clone URLs
 * are {@code file://} URIs of fixture repositories. Started once per JVM, like the fixtures; a test that changes what
 * it answers restores it ({@link #reset()}).
 */
public final class GitHubStub {

    /** Named like the prefix of the configured fixtures, so that a listed repository can take a configured id. */
    public static final String ORGANISATION = "fixture";
    public static final String SOURCE = "github:" + ORGANISATION;

    /** A repository as the stand-in lists it. */
    public record Listed(String name, String cloneUrl, boolean archived, boolean fork) {
    }

    private static final List<Listed> repositories = new CopyOnWriteArrayList<>();
    private static volatile int failWith;
    private static final HttpServer server = start();

    private GitHubStub() {
    }

    public static String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    /** Back to the listing of {@link DiscoveryFixtures#LISTED_ON_GITHUB}, answered successfully. */
    public static void reset() {
        repositories.clear();
        repositories.addAll(DiscoveryFixtures.LISTED_ON_GITHUB);
        failWith = 0;
    }

    /** Lists the repositories without the one of that name. */
    public static void remove(String name) {
        repositories.removeIf(repository -> repository.name().equals(name));
    }

    /** Answers every request with this HTTP status. */
    public static void failWith(int status) {
        failWith = status;
    }

    private static HttpServer start() {
        try {
            HttpServer started = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            started.createContext("/orgs/" + ORGANISATION + "/repos", GitHubStub::repositories);
            started.start();
            reset();
            return started;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void repositories(HttpExchange exchange) throws IOException {
        if (failWith != 0) {
            respond(exchange, failWith, "{\"message\": \"Server Error\"}");
            return;
        }
        String body = repositories.stream().map(repository -> """
                {"name": "%s", "clone_url": "%s", "default_branch": "main", "archived": %s, "fork": %s,
                 "owner": {"login": "%s"}, "private": false}""".formatted(repository.name(), repository.cloneUrl(),
                repository.archived(), repository.fork(), ORGANISATION)).collect(Collectors.joining(",", "[", "]"));
        respond(exchange, 200, body);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
