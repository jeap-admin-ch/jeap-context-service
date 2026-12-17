package ch.admin.bit.jeap.context.git;

import ch.admin.bit.jeap.context.domain.IndexingProperties;
import ch.admin.bit.jeap.context.domain.port.RepositoryDiscovery.DiscoveredRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lists the repositories of a GitHub organisation through the GitHub API (the REST API of github.com, or of a GitHub
 * Enterprise Server), page by page, following the {@code Link} header.
 * <ul>
 *     <li>With credentials of a <b>GitHub App</b>: the app's installation on the organisation
 *     ({@code GET /orgs/{org}/installation}, authenticated with the app's JWT), an installation token - with
 *     {@code contents: read} only, the same token cloning uses ({@link GitHubAppClient}) - and the repositories of the
 *     installation ({@code GET /installation/repositories}), checked against the {@code total_count} GitHub reports.
 *     The app sees exactly the repositories it is installed on, private and internal ones included.</li>
 *     <li>With <b>token</b> credentials: {@code GET /orgs/{org}/repos?type=all} with the token, which sees what its
 *     owner sees.</li>
 *     <li>Without credentials: the <b>public</b> repositories, unauthenticated ({@code GET /orgs/{org}/repos?type=public}).
 *     GitHub allows 60 unauthenticated requests per hour and address - one per hundred repositories of a source and
 *     discovery.</li>
 * </ul>
 * A listing that fails at any page fails as a whole. A page link to another host than the API's is refused, so that a
 * token is never sent elsewhere. Tokens are never part of a message.
 */
final class GitHubListing {

    static final String API_VERSION = "2022-11-28";
    /** At 100 repositories a page, 10,000 repositories per organisation - far beyond the size of typical organisations. */
    static final int MAX_PAGES = 100;
    private static final Pattern NEXT_LINK = Pattern.compile("<([^>]+)>\\s*;\\s*rel=\"next\"");

    private final GitCredentials credentials;
    private final HttpClient httpClient;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    GitHubListing(GitCredentials credentials) {
        this.credentials = credentials;
        this.httpClient = credentials.httpClient();
    }

    List<DiscoveredRepository> list(IndexingProperties.Source source)
            throws IOException, InterruptedException, GeneralSecurityException {
        String organisation = source.githubOrganisation();
        String orgRepos = "orgs/" + GitHubAppClient.segment(organisation) + "/repos?per_page=100&type=";
        if (source.credentials() == null) {
            URI api = GitHubAppClient.apiBase(source.apiUrl() == null ? GitProperties.Credentials.GITHUB_API_URL
                    : source.apiUrl());
            return pages(api, api.resolve(orgRepos + "public"), null, false).stream().map(Listed::repository).toList();
        }
        GitProperties.Credentials settings = credentials.settings(source.credentials());
        return switch (settings.type()) {
            case GITHUB_APP -> {
                GitHubAppClient app = credentials.app(source.credentials());
                String token = app.tokenForOrganisation(organisation);
                List<Listed> installed = pages(app.apiUrl(),
                        app.apiUrl().resolve("installation/repositories?per_page=100"), token, true);
                // an installation belongs to one account, so this keeps all of them; it is checked all the same
                yield installed.stream()
                        .filter(repository -> repository.owner() == null
                                || repository.owner().equalsIgnoreCase(organisation))
                        .map(Listed::repository)
                        .toList();
            }
            case TOKEN -> {
                String apiUrl = settings.apiUrl() != null ? settings.apiUrl()
                        : source.apiUrl() != null ? source.apiUrl() : GitProperties.Credentials.GITHUB_API_URL;
                URI api = GitHubAppClient.apiBase(apiUrl);
                yield pages(api, api.resolve(orgRepos + "all"), settings.token(), false).stream()
                        .map(Listed::repository).toList();
            }
            case BITBUCKET_TOKEN -> throw new IllegalStateException("A GitHub organisation is not listed with a "
                    + "Bitbucket token");
        };
    }

    /** A repository as listed, with the owner the listing names. */
    private record Listed(DiscoveredRepository repository, String owner) {
    }

    /** Every page of a listing, from the first; fails if any page fails. */
    private List<Listed> pages(URI api, URI first, String token, boolean installation)
            throws IOException, InterruptedException {
        List<Listed> found = new ArrayList<>();
        Long total = null;
        URI next = first;
        int page = 0;
        while (next != null) {
            page++;
            if (page > MAX_PAGES) {
                throw new IOException("the listing has more than %d pages".formatted(MAX_PAGES));
            }
            HttpRequest.Builder request = HttpRequest.newBuilder(next).GET()
                    .header("Accept", "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", API_VERSION)
                    .timeout(GitHubAppClient.REQUEST_TIMEOUT);
            if (token != null) {
                request.header("Authorization", "Bearer " + token);
            }
            HttpResponse<String> response = httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IOException("GitHub answered %d to %s (page %d)%s".formatted(response.statusCode(),
                        next.getPath(), page, rateLimit(response)));
            }
            JsonNode body = jsonMapper.readTree(response.body());
            JsonNode repositories = installation ? body.get("repositories") : body;
            if (repositories == null || !repositories.isArray()) {
                throw new IOException("GitHub answered %s (page %d) with no list of repositories"
                        .formatted(next.getPath(), page));
            }
            if (installation) {
                JsonNode count = body.get("total_count");
                total = count == null ? null : count.asLong();
            }
            for (JsonNode repository : repositories) {
                found.add(repository(repository));
            }
            next = nextPage(response, api);
        }
        if (total != null && found.size() != total) {
            throw new IOException("GitHub listed %d of the %d repositories it reported".formatted(found.size(), total));
        }
        return found;
    }

    private static Listed repository(JsonNode repository) throws IOException {
        String name = text(repository, "name");
        String cloneUrl = text(repository, "clone_url");
        if (name == null || cloneUrl == null) {
            throw new IOException("GitHub listed a repository without name or clone_url");
        }
        JsonNode owner = repository.get("owner");
        return new Listed(new DiscoveredRepository(name, cloneUrl, text(repository, "default_branch"),
                flag(repository, "archived"), flag(repository, "fork")), owner == null ? null : text(owner, "login"));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }

    private static boolean flag(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.asBoolean();
    }

    /** The next page of the {@code Link} header, if there is one - only on the host of the API. */
    private static URI nextPage(HttpResponse<String> response, URI api) throws IOException {
        String link = response.headers().firstValue("Link").orElse(null);
        if (link == null) {
            return null;
        }
        Matcher matcher = NEXT_LINK.matcher(link);
        if (!matcher.find()) {
            return null;
        }
        URI next = URI.create(matcher.group(1));
        if (!Objects.equals(next.getScheme(), api.getScheme()) || !Objects.equals(next.getHost(), api.getHost())
                || next.getPort() != api.getPort()) {
            throw new IOException("GitHub linked the next page on another host than the API: " + next.getHost());
        }
        return next;
    }

    /** Why GitHub refused, if it was the rate limit - the usual reason for a public listing. */
    private static String rateLimit(HttpResponse<String> response) {
        if ((response.statusCode() == 403 || response.statusCode() == 429)
                && "0".equals(response.headers().firstValue("X-RateLimit-Remaining").orElse(null))) {
            String reset = response.headers().firstValue("X-RateLimit-Reset")
                    .filter(seconds -> seconds.matches("\\d{1,12}"))
                    .map(seconds -> ", until " + Instant.ofEpochSecond(Long.parseLong(seconds))).orElse("");
            return ": the rate limit is exhausted" + reset;
        }
        return "";
    }
}
