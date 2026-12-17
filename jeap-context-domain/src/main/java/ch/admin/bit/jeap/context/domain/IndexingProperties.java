package ch.admin.bit.jeap.context.domain;

import ch.admin.bit.jeap.context.domain.catalog.RepositoryIds;
import ch.admin.bit.jeap.context.domain.ingest.FilePolicy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.time.Duration;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The configuration of the indexing service, below {@code jeap.context}: the repositories, how they are indexed and
 * the limits of search. The adapters have their own properties below the same prefix ({@code jeap.context.git},
 * {@code jeap.context.embedding}).
 * <p>
 * Only the repositories listed here, and those of the sources listed here, can ever be indexed: there is no API that
 * adds one, so which content the service holds is decided by whoever deploys the instance. A configuration error
 * fails the startup rather than the first request.
 *
 * @param repositories the Git repositories this instance indexes, listed one by one
 * @param sources      where further repositories are discovered: GitHub organisations and Bitbucket projects whose
 *                     repositories are indexed (see {@code RepositoryCatalog})
 * @param indexing     how repositories are read and split into chunks, and the limits of one repository
 * @param search       the limits of search and read
 */
@Validated
@ConfigurationProperties("jeap.context")
public record IndexingProperties(List<@Valid Repository> repositories,
                                 List<@Valid Source> sources,
                                 @Valid @DefaultValue Indexing indexing,
                                 @Valid @DefaultValue Search search) {

    public IndexingProperties {
        repositories = repositories == null ? List.of() : List.copyOf(repositories);
        Set<String> ids = new HashSet<>();
        for (Repository repository : repositories) {
            if (repository.id() != null && !ids.add(repository.id())) {
                throw new IllegalArgumentException(
                        "The repository id '%s' is configured more than once in jeap.context.repositories"
                                .formatted(repository.id()));
            }
        }
        sources = sources == null ? List.of() : List.copyOf(sources);
        Set<String> keys = new HashSet<>();
        for (Source source : sources) {
            // GitHub and Bitbucket both treat the names of organisations and project keys case-insensitively
            if (!keys.add(source.key().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("The source '%s' is configured more than once in "
                        .formatted(source.key()) + "jeap.context.sources");
            }
        }
    }

    /** A repository of the static list; the catalog ({@code RepositoryCatalog}) knows the discovered ones too. */
    public Optional<Repository> repository(String id) {
        return repositories.stream().filter(repository -> repository.id().equals(id)).findFirst();
    }

    public List<String> repositoryIds() {
        return repositories.stream().map(Repository::id).toList();
    }

    /**
     * A Git repository to index.
     *
     * @param id              the stable id the repository is known by in the API and in every search result - a slug,
     *                        so that it can be used in a URL path and in the tenant part of a semantic role
     * @param uri             where the repository is cloned from. It must not carry credentials: the URI is returned
     *                        by the API, and credentials will be configured separately
     * @param branch          the branch to index, or none for the default branch of the remote
     * @param excludePatterns glob patterns of paths not to index in this repository, in addition to
     *                        {@code jeap.context.indexing.exclude-patterns}
     * @param credentials     the name of the credentials to clone with ({@code jeap.context.git.credentials.<name>}),
     *                        or none for a public repository
     * @param includePatterns glob patterns of paths to index in this repository, in addition to
     *                        {@code jeap.context.indexing.include-patterns}
     */
    public record Repository(
            @NotBlank @Pattern(regexp = "[a-z0-9]+(-[a-z0-9]+)*", message = "must be a lower-case slug") String id,
            @NotBlank String uri,
            String branch,
            List<String> excludePatterns,
            String credentials,
            List<String> includePatterns,
            @DefaultValue("default") @NotBlank @Pattern(regexp = "[a-z0-9]+(-[a-z0-9]+)*") String corpus) {

        public Repository {
            if (uri != null && !uri.isBlank() && URI.create(uri).getUserInfo() != null) {
                throw new IllegalArgumentException(
                        "The URI of the repository '%s' must not contain credentials".formatted(id));
            }
            excludePatterns = globs("jeap.context.repositories[%s].exclude-patterns".formatted(id), excludePatterns,
                    List.of());
            includePatterns = globs("jeap.context.repositories[%s].include-patterns".formatted(id), includePatterns,
                    List.of());
        }
    }

    /**
     * A source of repositories: every repository of a GitHub organisation or of a Bitbucket project, as the API of
     * GitHub or Bitbucket lists it, except those filtered out. The repositories are discovered at runtime; their ids
     * are derived from the source and their names (see {@code RepositoryIds}). A source names exactly one of
     * {@code github-organisation} and {@code bitbucket-project}.
     *
     * @param githubOrganisation  the organisation (its login, e.g. {@code Example-Services})
     * @param bitbucketProject    the key of a Bitbucket project (e.g. {@code JEAP})
     * @param credentials         the name of the credentials ({@code jeap.context.git.credentials.<name>}) to list
     *                            and clone the repositories with, or none to list only what anonymous users may see
     * @param apiUrl              the server of a source without credentials: the GitHub API,
     *                            {@code https://api.github.com} if none; the base URL of the Bitbucket server, required
     *                            for a Bitbucket project without credentials. With credentials, the server of the
     *                            credentials is used
     * @param includeRepositories glob patterns of the repository names to index ({@code *}, {@code ?},
     *                            {@code {a,b}}), matched against the whole name, ignoring case; none for all. The name
     *                            of a Bitbucket repository is its slug
     * @param excludeRepositories glob patterns of the repository names not to index, even if included
     * @param includeArchived     whether archived repositories are indexed
     * @param includeForks        whether forks are indexed
     * @param idPrefix            what the id of every repository of the source starts with, ending with {@code -}: as
     *                            configured (a lower-case slug, {@code shop} or {@code shop-}), or the source's name as a
     *                            slug ({@code example-services-} for the organisation {@code Example-Services}) if none is configured
     * @param includePatterns     glob patterns of paths to index in the repositories of the source, in addition to
     *                            {@code jeap.context.indexing.include-patterns}
     * @param excludePatterns     glob patterns of paths not to index in the repositories of the source, in addition to
     *                            {@code jeap.context.indexing.exclude-patterns}
     */
    public record Source(String githubOrganisation,
                         String bitbucketProject,
                         String credentials,
                         String apiUrl,
                         List<String> includeRepositories,
                         List<String> excludeRepositories,
                         @DefaultValue("false") boolean includeArchived,
                         @DefaultValue("false") boolean includeForks,
                         String idPrefix,
                         List<String> includePatterns,
                         List<String> excludePatterns,
                         @DefaultValue("default") @NotBlank @Pattern(regexp = "[a-z0-9]+(-[a-z0-9]+)*") String corpus) {

        private static final java.util.regex.Pattern ID_PREFIX =
                java.util.regex.Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*-?");

        /** What a source lists the repositories of. */
        public enum Kind {
            /** The repositories of a GitHub organisation. */
            GITHUB("github"),
            /** The repositories of a project of a Bitbucket server. */
            BITBUCKET("bitbucket");

            private final String id;

            Kind(String id) {
                this.id = id;
            }

            /** How the kind is named in the key of a source and in the API: {@code github}, {@code bitbucket}. */
            public String id() {
                return id;
            }
        }

        public Source {
            githubOrganisation = trimToNull(githubOrganisation);
            bitbucketProject = trimToNull(bitbucketProject);
            if (githubOrganisation == null && bitbucketProject == null) {
                throw new IllegalArgumentException(
                        "Every entry of jeap.context.sources needs a github-organisation or a bitbucket-project");
            }
            if (githubOrganisation != null && bitbucketProject != null) {
                throw new IllegalArgumentException(("The entry of jeap.context.sources with the github-organisation "
                        + "'%s' and the bitbucket-project '%s' must name only one of them")
                        .formatted(githubOrganisation, bitbucketProject));
            }
            Kind kind = githubOrganisation != null ? Kind.GITHUB : Kind.BITBUCKET;
            String name = githubOrganisation != null ? githubOrganisation : bitbucketProject;
            String property = "jeap.context.sources[%s:%s]".formatted(kind.id(), name);
            credentials = trimToNull(credentials);
            apiUrl = trimToNull(apiUrl);
            if (apiUrl != null) {
                URI uri = URI.create(apiUrl);
                if (!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme()) || uri.getUserInfo() != null) {
                    throw new IllegalArgumentException("%s.api-url must be an http(s) URL without credentials"
                            .formatted(property));
                }
            }
            if (kind == Kind.BITBUCKET && credentials == null && apiUrl == null) {
                throw new IllegalArgumentException(("%s needs credentials (of the type bitbucket-token) or an api-url: "
                        + "the base URL of the Bitbucket server, e.g. https://bitbucket.example.org")
                        .formatted(property));
            }
            if (idPrefix == null) {
                idPrefix = RepositoryIds.slug(name);
                if (idPrefix.isEmpty()) {
                    throw new IllegalArgumentException("%s needs an id-prefix: its name has no letter or digit"
                            .formatted(property));
                }
            } else if (!ID_PREFIX.matcher(idPrefix).matches()) {
                throw new IllegalArgumentException(("%s.id-prefix '%s' must be a non-empty lower-case slug, optionally "
                        + "ending with '-' (e.g. 'shop-'); leave it out for the name of the source")
                        .formatted(property, idPrefix));
            }
            idPrefix = idPrefix.endsWith("-") ? idPrefix : idPrefix + "-";
            includeRepositories = globs(property + ".include-repositories", includeRepositories, List.of());
            excludeRepositories = globs(property + ".exclude-repositories", excludeRepositories, List.of());
            includePatterns = globs(property + ".include-patterns", includePatterns, List.of());
            excludePatterns = globs(property + ".exclude-patterns", excludePatterns, List.of());
        }

        public Kind kind() {
            return githubOrganisation != null ? Kind.GITHUB : Kind.BITBUCKET;
        }

        /** The organisation or the project key, as configured. */
        public String name() {
            return githubOrganisation != null ? githubOrganisation : bitbucketProject;
        }

        /**
         * What identifies the source in the status, the API and the meters: {@code github:<organisation>} or
         * {@code bitbucket:<project key>}.
         */
        public String key() {
            return kind().id() + ":" + name();
        }

        private static String trimToNull(String value) {
            return value == null || value.isBlank() ? null : value.trim();
        }
    }

    /**
     * @param maxFileSize     a file larger than this is neither read nor chunked; it is counted as oversize
     * @param chunkSize       target size of a chunk in characters. Small enough that the embedding model sees nearly
     *                        all of a chunk of code or documentation with its path (256 tokens, about 3.2 characters
     *                        per token); what lies beyond is found by keywords only
     * @param leaseTimeout    after this time, an indexing run that holds a repository is considered dead, and another
     *                        instance may index the repository
     * @param concurrency     how many repositories one instance indexes at the same time
     * @param includePatterns    glob patterns of the paths to index in every repository. Replaces the default list
     *                           ({@link FilePolicy#DEFAULT_INCLUDE_PATTERNS}) when set; must not be empty
     * @param excludePatterns    glob patterns of the paths not to index in any repository, even if they match an
     *                           include pattern. Replaces the default list ({@link FilePolicy#DEFAULT_EXCLUDE_PATTERNS})
     *                           when set
     * @param embeddingBatchSize how many chunks are embedded in one call of the embedding model
     * @param schedule           a Spring cron expression on which every repository is indexed, or {@code -} for none.
     *                           Nightly before midnight by default, so that a long run ends before the next working
     *                           day, and off the full hour, when other jobs tend to run
     * @param scheduleZone       the time zone the schedule is evaluated in - fixed, so that the time of the run does
     *                           not depend on the zone of the container (UTC on ECS)
     * @param limits             the limits of one repository
     * @param removalGrace       how long a repository must have been neither configured nor discovered before it is
     *                           removed from the index - so that one that vanishes briefly (renamed, transferred,
     *                           excluded by mistake) keeps its index. Counted from the first check that missed it;
     *                           checked after every discovery, and only when every source has been listed
     *                           successfully
     */
    public record Indexing(@DefaultValue("1MB") DataSize maxFileSize,
                           @DefaultValue("700") @Min(200) int chunkSize,
                           @DefaultValue("2h") Duration leaseTimeout,
                           @DefaultValue("1") @Min(1) int concurrency,
                           List<String> includePatterns,
                           List<String> excludePatterns,
                           @DefaultValue("32") @Min(1) int embeddingBatchSize,
                           @DefaultValue(Indexing.DEFAULT_SCHEDULE) String schedule,
                           @DefaultValue(Indexing.DEFAULT_SCHEDULE_ZONE) ZoneId scheduleZone,
                           @Valid @DefaultValue Limits limits,
                           @DefaultValue(Indexing.DEFAULT_REMOVAL_GRACE) Duration removalGrace) {

        /** Every night at 23:17. */
        public static final String DEFAULT_SCHEDULE = "0 17 23 * * *";
        public static final String DEFAULT_SCHEDULE_ZONE = "Europe/Zurich";
        /** The value of {@code schedule} that switches the schedule off, as for Spring's {@code @Scheduled}. */
        public static final String NO_SCHEDULE = "-";
        public static final String DEFAULT_REMOVAL_GRACE = "15m";

        public Indexing {
            positive("jeap.context.indexing.max-file-size", maxFileSize);
            includePatterns = globs("jeap.context.indexing.include-patterns", includePatterns,
                    FilePolicy.DEFAULT_INCLUDE_PATTERNS);
            if (includePatterns.isEmpty()) {
                throw new IllegalArgumentException("jeap.context.indexing.include-patterns must not be empty: "
                        + "without an include pattern, no file would be indexed");
            }
            excludePatterns = globs("jeap.context.indexing.exclude-patterns", excludePatterns,
                    FilePolicy.DEFAULT_EXCLUDE_PATTERNS);
            scheduleZone = scheduleZone == null ? ZoneId.of(DEFAULT_SCHEDULE_ZONE) : scheduleZone;
            if (isSchedule(schedule) && !CronExpression.isValidExpression(schedule)) {
                throw new IllegalArgumentException(("jeap.context.indexing.schedule '%s' is not a valid cron "
                        + "expression (six fields: second minute hour day month weekday), nor '-' for none")
                        .formatted(schedule));
            }
            // unbound only when the record is created without the binder, as in tests
            if (leaseTimeout == null || leaseTimeout.toMillis() < 3) {
                throw new IllegalArgumentException("jeap.context.indexing.lease-timeout must be at least 3ms");
            }
            removalGrace = removalGrace == null ? Duration.ZERO : removalGrace;
            if (removalGrace.isNegative()) {
                throw new IllegalArgumentException("jeap.context.indexing.removal-grace must not be negative");
            }
        }

        /** Whether repositories are indexed on a schedule. */
        public boolean scheduled() {
            return isSchedule(schedule);
        }

        private static boolean isSchedule(String schedule) {
            return schedule != null && !schedule.isBlank() && !NO_SCHEDULE.equals(schedule.trim());
        }
    }

    /** The patterns, or the defaults if none are configured; each must be a valid glob pattern. */
    private static List<String> globs(String property, List<String> patterns, List<String> defaults) {
        if (patterns == null) {
            return defaults;
        }
        for (String pattern : patterns) {
            try {
                FilePolicy.glob(pattern);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("%s: %s".formatted(property, e.getMessage()), e);
            }
        }
        return List.copyOf(patterns);
    }

    private static void positive(String property, DataSize size) {
        if (size == null || size.toBytes() <= 0) {
            throw new IllegalArgumentException(property + " must be greater than zero");
        }
    }

    /**
     * The limits of one repository. A run that exceeds one stops with the outcome {@code LIMIT_EXCEEDED} and
     * publishes nothing: an index that silently lacks part of a repository would answer wrongly without saying so.
     * The defaults are about ten times the largest repositories we have measured.
     *
     * @param maxCloneSize   the fetched commit on disk (Git objects, compressed)
     * @param maxFiles       files indexed
     * @param maxIndexedSize text indexed, summed over the files
     * @param maxChunks      chunks written
     */
    public record Limits(@DefaultValue("500MB") DataSize maxCloneSize,
                         @DefaultValue("25000") @Min(1) int maxFiles,
                         @DefaultValue("250MB") DataSize maxIndexedSize,
                         @DefaultValue("250000") @Min(1) int maxChunks) {

        public Limits {
            positive("jeap.context.indexing.limits.max-clone-size", maxCloneSize);
            positive("jeap.context.indexing.limits.max-indexed-size", maxIndexedSize);
        }
    }

    /**
     * @param candidates        how many candidates each retrieval path contributes to the fusion
     * @param defaultLimit      results returned when the caller asks for no limit
     * @param maxLimit          upper bound of the results a caller may ask for
     * @param maxSnippetChars   upper bound of the content returned per result
     * @param maxReadLines      upper bound of the lines one read returns
     * @param commonTermPercent a term of the query that more than this percentage of all indexed chunks contain is
     *                          left out of the keyword search ({@code jeap} in an index of jEAP repositories, or
     *                          {@code import}): it would match nearly everything and rank chunks for how often they
     *                          repeat it. If every term is that common, the two rarest are kept. 100 keeps every term
     * @param maxLexicalTerms   upper bound of the terms of one keyword search, the rarest first: a pasted stack trace
     *                          would otherwise match nearly every chunk and take seconds
     * @param typoTolerance     whether a query word that no chunk or only a few contain is corrected to the most
     *                          similar indexed term within a small edit distance ({@code sequentail} to
     *                          {@code sequential}); needs {@code pg_trgm} in the database, without it search runs as if
     *                          this were off
     * @param typoMaxWordChunks a query word that at most this many chunks contain may be a typo; a word no chunk
     *                          contains is replaced with its correction, a word some chunks contain keeps them and is
     *                          searched together with its correction. 0 corrects only words no chunk contains
     * @param typoMinFrequencyRatio a word some chunks contain is corrected only to a term that at least this many times
     *                          as many chunks contain - so that a rare but real term is not taken for a typo of
     *                          another rare one
     */
    public record Search(@DefaultValue("50") @Min(1) int candidates,
                         @DefaultValue("10") @Min(1) int defaultLimit,
                         @DefaultValue("50") @Min(1) int maxLimit,
                         @DefaultValue("2000") @Min(100) int maxSnippetChars,
                         @DefaultValue("2000") @Min(1) int maxReadLines,
                         @DefaultValue("10") @Min(1) @Max(100) int commonTermPercent,
                         @DefaultValue("12") @Min(1) int maxLexicalTerms,
                         @DefaultValue("true") boolean typoTolerance,
                         @DefaultValue("3") @Min(0) @Max(20) int typoMaxWordChunks,
                         @DefaultValue("20") @Min(2) int typoMinFrequencyRatio) {
    }
}
