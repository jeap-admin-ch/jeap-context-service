package ch.admin.bit.jeap.context.git;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

/**
 * How repositories are fetched, below {@code jeap.context.git}.
 *
 * @param workDirectory where the clones of a run are created, below the temporary directory by default. Nothing in
 *                      it outlives a run.
 * @param timeout       timeout of each network operation of a clone
 * @param credentials   named credentials a repository refers to with {@code credentials: <name>}
 */
@ConfigurationProperties("jeap.context.git")
public record GitProperties(Path workDirectory, @DefaultValue("3m") Duration timeout,
                            Map<String, Credentials> credentials) {

    public GitProperties {
        if (workDirectory == null) {
            workDirectory = Path.of(System.getProperty("java.io.tmpdir"), "jeap-context");
        }
        credentials = credentials == null ? Map.of() : Map.copyOf(credentials);
    }

    public enum Type {
        /** A GitHub App installed on the repositories' organisation: short-lived installation tokens. */
        GITHUB_APP,
        /** An access token sent as HTTP basic credentials: a GitHub fine-grained token, a Bitbucket HTTP token. */
        TOKEN,
        /**
         * A Bitbucket HTTP access token - of a project, a repository or a user - sent as {@code Authorization: Bearer}
         * to the REST API and to Git, so that no user name is needed.
         */
        BITBUCKET_TOKEN
    }

    /**
     * @param type       how to authenticate
     * @param appId      the GitHub App's id ({@code github-app})
     * @param privateKey the GitHub App's private key in PEM, PKCS#1 or PKCS#8 ({@code github-app})
     * @param apiUrl     the GitHub API ({@code github-app}, and {@code token} when used for GitHub discovery);
     *                   {@code https://api.github.com} by default for a GitHub App. GitHub Enterprise Server has its
     *                   own. A generic {@code token} without an API URL is bound to the clone server of the repository
     *                   that refers to it, which also supports Bitbucket HTTP tokens. The base URL of the Bitbucket
     *                   server is required for {@code bitbucket-token}, e.g. {@code https://bitbucket.example.org}
     * @param username   the user name sent with the token ({@code token}); GitHub ignores it, Bitbucket needs one
     * @param token      the access token ({@code token}, {@code bitbucket-token})
     */
    public record Credentials(Type type, String appId, String privateKey, String apiUrl,
                              @DefaultValue("x-access-token") String username, String token) {

        public static final String GITHUB_API_URL = "https://api.github.com";

        public Credentials {
            apiUrl = apiUrl == null || apiUrl.isBlank() ? null : apiUrl.trim();
            if (apiUrl == null && type == Type.GITHUB_APP) {
                apiUrl = GITHUB_API_URL;
            }
        }

        @Override
        public String toString() {
            // never print the secrets
            return "Credentials[type=" + type + ", appId=" + appId + ", apiUrl=" + apiUrl + "]";
        }
    }
}
