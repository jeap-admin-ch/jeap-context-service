package ch.admin.bit.jeap.context.git;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.eclipse.jgit.transport.CredentialItem;
import org.eclipse.jgit.transport.URIish;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * The GitHub App flow of a clone against a local stand-in for the GitHub API: the JWT the app signs, the installation
 * lookup, the token exchange and the cache ({@link GitHubAppClient}), handed to JGit.
 */
class GitHubAppCredentialsProviderTest {

    private static final KeyPair KEYS = keyPair();

    private HttpServer server;
    private final List<String> requests = new ArrayList<>();
    private final List<String> authorizations = new ArrayList<>();
    private final List<String> tokenRequests = new ArrayList<>();

    @BeforeEach
    void startGitHub() throws Exception {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/repos/Example-Services/wvs-communication-scs/installation", exchange -> {
            record(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, 200, "{\"id\": 4711}");
        });
        server.createContext("/app/installations/4711/access_tokens", exchange -> {
            record(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"));
            synchronized (this) {
                tokenRequests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            }
            respond(exchange, 201, "{\"token\": \"ghs_installation_token\", \"expires_at\": \"2026-11-03T13:00:00Z\"}");
        });
        server.start();
    }

    @AfterEach
    void stopGitHub() {
        server.stop(0);
    }

    @Test
    void providesTheInstallationToken_andCachesIt() throws Exception {
        GitHubAppCredentialsProvider provider = provider(Instant.parse("2026-11-03T12:00:00Z"));
        CredentialItem.Username username = new CredentialItem.Username();
        CredentialItem.Password password = new CredentialItem.Password();
        URIish uri = repositoryUri();

        assertThat(provider.get(uri, username, password)).isTrue();
        assertThat(provider.get(uri, new CredentialItem.Username(), new CredentialItem.Password())).isTrue();

        assertThat(username.getValue()).isEqualTo("x-access-token");
        assertThat(new String(password.getValue())).isEqualTo("ghs_installation_token");
        // the second call is served from the cache
        assertThat(requests).containsExactly(
                "GET /repos/Example-Services/wvs-communication-scs/installation",
                "POST /app/installations/4711/access_tokens");
        assertThat(authorizations).allSatisfy(header -> assertThat(header).startsWith("Bearer "));
    }

    @Test
    void token_isRequestedWithReadAccessToContentsOnly() throws Exception {
        provider(Instant.parse("2026-11-03T12:00:00Z"))
                .get(repositoryUri(), new CredentialItem.Password());

        assertThat(tokenRequests).singleElement().satisfies(body -> {
            JsonNode request = JsonMapper.builder().build().readTree(body);
            assertThat(request.properties()).hasSize(1);
            assertThat(request.get("permissions").properties()).hasSize(1);
            assertThat(request.get("permissions").get("contents").asString()).isEqualTo("read");
        });
    }

    @Test
    void tokenNearItsExpiry_isRenewed() throws Exception {
        GitHubAppCredentialsProvider provider = provider(Instant.parse("2026-11-03T12:56:00Z"));
        URIish uri = repositoryUri();

        provider.get(uri, new CredentialItem.Password());
        provider.get(uri, new CredentialItem.Password());

        assertThat(requests).filteredOn(request -> request.startsWith("POST")).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void jwt_isSignedWithTheAppKey_andNamesTheApp(boolean pkcs1) throws Exception {
        Instant now = Instant.parse("2026-11-03T12:00:00Z");
        SignedJWT jwt = SignedJWT.parse(provider(now, pkcs1 ? pkcs1Pem() : pkcs8Pem()).client().jwt());

        assertThat(jwt.verify(new RSASSAVerifier((RSAPublicKey) KEYS.getPublic()))).isTrue();
        assertThat(jwt.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
        assertThat(jwt.getHeader().getType()).isEqualTo(JOSEObjectType.JWT);
        JWTClaimsSet claims = jwt.getJWTClaimsSet();
        assertThat(claims.getIssuer()).isEqualTo("123456");
        assertThat(claims.getIssueTime()).isEqualTo(Date.from(now.minusSeconds(60)));
        assertThat(claims.getExpirationTime()).isEqualTo(Date.from(now.plusSeconds(540)));
        assertThat(claims.getClaims()).containsOnlyKeys("iss", "iat", "exp");
    }

    @Test
    void readsPkcs1Keys_asGitHubIssuesThem() {
        assertThat(GitHubAppClient.parsePrivateKey(pkcs1Pem()).getEncoded())
                .isEqualTo(KEYS.getPrivate().getEncoded());
    }

    @Test
    void readsPkcs8Keys() {
        assertThat(GitHubAppClient.parsePrivateKey(pkcs8Pem()).getEncoded())
                .isEqualTo(KEYS.getPrivate().getEncoded());
    }

    @Test
    void readsKeysOnOneLine_orIndented() {
        String oneLine = pkcs1Pem().replaceAll("\\s+", " ");
        String indented = pkcs8Pem().indent(4);

        assertThat(GitHubAppClient.parsePrivateKey(oneLine).getEncoded())
                .isEqualTo(KEYS.getPrivate().getEncoded());
        assertThat(GitHubAppClient.parsePrivateKey(indented).getEncoded())
                .isEqualTo(KEYS.getPrivate().getEncoded());
    }

    @Test
    void malformedKey_failsWhenTheProviderIsCreated() {
        String corrupt = "-----BEGIN RSA PRIVATE KEY-----\nnot base64 at all!\n-----END RSA PRIVATE KEY-----\n";

        assertThatIllegalArgumentException().isThrownBy(() -> provider(Instant.now(), corrupt))
                .withMessageStartingWith("The GitHub App private key cannot be read");
        assertThatIllegalArgumentException().isThrownBy(() -> provider(Instant.now(), "no PEM at all"))
                .withMessageStartingWith("The GitHub App private key is no unencrypted private key in PEM");
    }

    @Test
    void nonRsaKey_isRejected() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        String pem = pem("PRIVATE KEY", generator.generateKeyPair().getPrivate().getEncoded());

        assertThatIllegalArgumentException().isThrownBy(() -> provider(Instant.now(), pem))
                .withMessage("The GitHub App private key has the algorithm EC, GitHub Apps sign with RSA");
    }

    @Test
    void unknownRepository_providesNoCredentials() throws Exception {
        assertThat(provider(Instant.now()).get(new URIish(apiUrl() + "/other/repository"),
                new CredentialItem.Password())).isFalse();
    }

    @Test
    void neverRequestsOrProvidesAToken_forAnotherServer() {
        GitHubAppCredentialsProvider provider = provider(Instant.now());

        assertThatIllegalStateException().isThrownBy(() -> provider.get(
                        new URIish("https://evil.example.org/Example-Services/wvs-communication-scs.git"),
                        new CredentialItem.Password()))
                .withMessageContaining("The credentials 'app' are for " + apiUrl())
                .withMessageContaining("not for https://evil.example.org");
        assertThat(requests).isEmpty();
    }

    private GitHubAppCredentialsProvider provider(Instant now) {
        return provider(now, pkcs8Pem());
    }

    private GitHubAppCredentialsProvider provider(Instant now, String pem) {
        String apiUrl = apiUrl();
        return new GitHubAppCredentialsProvider(new GitHubAppClient("123456", pem, apiUrl,
                HttpClient.newHttpClient(), Clock.fixed(now, ZoneOffset.UTC)), "app",
                java.net.URI.create(apiUrl));
    }

    private URIish repositoryUri() throws java.net.URISyntaxException {
        return new URIish(apiUrl() + "/Example-Services/wvs-communication-scs.git");
    }

    private String apiUrl() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    private synchronized void record(String request, String authorization) {
        requests.add(request);
        authorizations.add(authorization);
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static String pkcs8Pem() {
        return pem("PRIVATE KEY", KEYS.getPrivate().getEncoded());
    }

    /** The RSA key itself (PKCS#1), as GitHub hands it out, without the PKCS#8 wrapping of {@code getEncoded()}. */
    private static String pkcs1Pem() {
        try {
            return pem("RSA PRIVATE KEY", PrivateKeyInfo.getInstance(KEYS.getPrivate().getEncoded())
                    .parsePrivateKey().toASN1Primitive().getEncoded());
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder().encodeToString(der)
                + "\n-----END " + type + "-----\n";
    }

    private static KeyPair keyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
