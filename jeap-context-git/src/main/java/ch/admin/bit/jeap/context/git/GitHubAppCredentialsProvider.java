package ch.admin.bit.jeap.context.git;

import org.eclipse.jgit.errors.UnsupportedCredentialItem;
import org.eclipse.jgit.transport.CredentialItem;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.URIish;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.security.GeneralSecurityException;

/**
 * Credentials of a GitHub App for JGit: for the repository being fetched, an installation access token of the app's
 * installation on its owner ({@link GitHubAppClient}), sent as the password of the user {@code x-access-token}.
 */
public class GitHubAppCredentialsProvider extends CredentialsProvider {

    private static final Logger log = LoggerFactory.getLogger(GitHubAppCredentialsProvider.class);

    private final GitHubAppClient client;
    private final String name;
    private final URI server;

    GitHubAppCredentialsProvider(GitHubAppClient client, String name, URI server) {
        this.client = client;
        this.name = name;
        this.server = server;
    }

    GitHubAppClient client() {
        return client;
    }

    @Override
    public boolean isInteractive() {
        return false;
    }

    @Override
    public boolean supports(CredentialItem... items) {
        for (CredentialItem item : items) {
            if (!(item instanceof CredentialItem.Username) && !(item instanceof CredentialItem.Password)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean get(URIish uri, CredentialItem... items) throws UnsupportedCredentialItem {
        GitCredentials.requireServer(name, server, uri);
        String[] parts = uri.getPath().replaceAll("^/+", "").replaceAll("\\.git$", "").split("/");
        if (parts.length < 2) {
            return false;
        }
        String token;
        try {
            token = client.tokenForRepository(parts[0], parts[1]);
        } catch (IOException | GeneralSecurityException e) {
            log.warn("No GitHub App token for {}: {}", uri, e.getMessage());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        for (CredentialItem item : items) {
            switch (item) {
                case CredentialItem.Username username -> username.setValue("x-access-token");
                case CredentialItem.Password password -> password.setValue(token.toCharArray());
                default -> throw new UnsupportedCredentialItem(uri, item.getPromptText());
            }
        }
        return true;
    }
}
