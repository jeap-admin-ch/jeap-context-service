package ch.admin.bit.jeap.context.git;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.openssl.PEMKeyPair;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A GitHub App towards the GitHub API: the JWT the app signs with its private key, the lookup of its installation on
 * a repository or an organisation, and installation access tokens. Tokens are cached per installation until shortly
 * before they expire (GitHub issues them for an hour), so cloning and discovery share one token per installation.
 * <p>
 * Every token is requested with the permission {@code contents: read} only - all a clone needs; GitHub adds
 * {@code metadata: read} itself, which is what listing the repositories of the installation needs. So the service
 * never holds a token that can write, even if the app it uses has more permissions, e.g. an app shared with build
 * pipelines. GitHub refuses the request (422) if the app lacks the permission. A token is never logged, and never
 * part of an exception message.
 * <p>
 * The approach of {@code jeap-message-contract-service}: the JWT is signed with Nimbus JOSE+JWT (RS256), and the PEM
 * key is read with BouncyCastle's {@link PEMParser}, as PKCS#1 ({@code BEGIN RSA PRIVATE KEY}, as GitHub hands it out)
 * or PKCS#8 ({@code BEGIN PRIVATE KEY}). The key is converted with the JDK's own RSA implementation; BouncyCastle is
 * not registered as a security provider.
 */
public class GitHubAppClient {

    static final String TOKEN_REQUEST = "{\"permissions\":{\"contents\":\"read\"}}";
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration TOKEN_MARGIN = Duration.ofMinutes(5);

    private final String appId;
    private final JWSSigner signer;
    private final URI apiUrl;
    private final HttpClient httpClient;
    private final Clock clock;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    /** Installation ids by {@code owner/repository} or by {@code orgs/organisation}. */
    private final Map<String, Long> installations = new ConcurrentHashMap<>();
    private final Map<Long, CachedToken> tokens = new ConcurrentHashMap<>();

    private record CachedToken(String token, Instant expiresAt) {
    }

    /**
     * @throws IllegalArgumentException if the app id or the key is missing, or the key cannot be read - at startup,
     *                                  when the credentials are created
     */
    GitHubAppClient(String appId, String privateKeyPem, String apiUrl, HttpClient httpClient, Clock clock) {
        if (appId == null || appId.isBlank() || privateKeyPem == null || privateKeyPem.isBlank()) {
            throw new IllegalArgumentException("A GitHub App needs app-id and private-key");
        }
        this.appId = appId;
        this.signer = new RSASSASigner(parsePrivateKey(privateKeyPem));
        this.apiUrl = apiBase(apiUrl);
        this.httpClient = httpClient;
        this.clock = clock;
    }

    /** The API, ending with a slash so that paths resolve below it. */
    static URI apiBase(String apiUrl) {
        return URI.create(apiUrl.endsWith("/") ? apiUrl : apiUrl + "/");
    }

    URI apiUrl() {
        return apiUrl;
    }

    /** An installation token for the installation of the app on the owner of a repository. */
    String tokenForRepository(String owner, String repository)
            throws IOException, InterruptedException, GeneralSecurityException {
        return installationToken(installation(owner + "/" + repository,
                "repos/" + segment(owner) + "/" + segment(repository) + "/installation"));
    }

    /** An installation token for the installation of the app on an organisation. */
    String tokenForOrganisation(String organisation)
            throws IOException, InterruptedException, GeneralSecurityException {
        return installationToken(installation("orgs/" + organisation,
                "orgs/" + segment(organisation) + "/installation"));
    }

    private long installation(String key, String path) throws IOException, InterruptedException,
            GeneralSecurityException {
        Long installation = installations.get(key);
        if (installation == null) {
            JsonNode response = send(HttpRequest.newBuilder(apiUrl.resolve(path)).GET(), 200);
            installation = response.get("id").asLong();
            installations.put(key, installation);
        }
        return installation;
    }

    private String installationToken(long installation)
            throws IOException, InterruptedException, GeneralSecurityException {
        CachedToken cached = tokens.get(installation);
        if (cached != null && clock.instant().isBefore(cached.expiresAt().minus(TOKEN_MARGIN))) {
            return cached.token();
        }
        JsonNode response = send(HttpRequest.newBuilder(apiUrl.resolve("app/installations/" + installation
                + "/access_tokens")).POST(HttpRequest.BodyPublishers.ofString(TOKEN_REQUEST)), 201);
        CachedToken token = new CachedToken(response.get("token").asString(),
                Instant.parse(response.get("expires_at").asString()));
        tokens.put(installation, token);
        return token.token();
    }

    private JsonNode send(HttpRequest.Builder request, int expectedStatus)
            throws IOException, InterruptedException, GeneralSecurityException {
        HttpResponse<String> response = httpClient.send(request
                .header("Authorization", "Bearer " + jwt())
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", GitHubListing.API_VERSION)
                .timeout(REQUEST_TIMEOUT)
                .build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != expectedStatus) {
            throw new IOException("GitHub answered " + response.statusCode() + " to " + response.uri().getPath());
        }
        return jsonMapper.readTree(response.body());
    }

    /** The app's JWT: issued a minute in the past against clock drift, valid for nine minutes (GitHub allows ten). */
    String jwt() throws GeneralSecurityException {
        Instant now = clock.instant();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issueTime(Date.from(now.minusSeconds(60)))
                .expirationTime(Date.from(now.plusSeconds(540)))
                .issuer(appId)
                .build();
        JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).build();
        SignedJWT jwt = new SignedJWT(header, claims);
        try {
            jwt.sign(signer);
        } catch (JOSEException e) {
            throw new GeneralSecurityException("The GitHub App JWT cannot be signed", e);
        }
        return jwt.serialize();
    }

    /** A path segment: an owner or repository name, encoded so that it cannot change the path. */
    static String segment(String name) {
        return URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /**
     * @throws IllegalArgumentException if the PEM holds no unencrypted RSA private key - at startup, when the
     *                                  credentials are created
     */
    static PrivateKey parsePrivateKey(String pem) {
        // PEMParser needs the markers on lines of their own; a key passed in an environment variable often arrives on
        // one line, or indented
        String normalized = pem.replaceAll("\\s*(-----(BEGIN|END) [A-Z0-9 ]+-----)\\s*", "\n$1\n");
        Object object;
        try (PEMParser parser = new PEMParser(new StringReader(normalized))) {
            object = parser.readObject();
        } catch (IOException | RuntimeException e) {
            // the message only, never the key
            throw new IllegalArgumentException("The GitHub App private key cannot be read: " + e.getMessage(), e);
        }
        JcaPEMKeyConverter converter = new JcaPEMKeyConverter();
        PrivateKey key;
        try {
            key = switch (object) {
                case PEMKeyPair pkcs1 -> converter.getKeyPair(pkcs1).getPrivate();
                case PrivateKeyInfo pkcs8 -> converter.getPrivateKey(pkcs8);
                case null, default -> throw new IllegalArgumentException("The GitHub App private key is no "
                        + "unencrypted private key in PEM (BEGIN RSA PRIVATE KEY or BEGIN PRIVATE KEY)");
            };
        } catch (IOException e) {
            throw new IllegalArgumentException("The GitHub App private key cannot be read: " + e.getMessage(), e);
        }
        if (!"RSA".equals(key.getAlgorithm())) {
            throw new IllegalArgumentException("The GitHub App private key has the algorithm %s, GitHub Apps sign "
                    .formatted(key.getAlgorithm()) + "with RSA");
        }
        return key;
    }
}
