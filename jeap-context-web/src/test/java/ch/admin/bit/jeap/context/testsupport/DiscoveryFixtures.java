package ch.admin.bit.jeap.context.testsupport;

import java.util.List;

/**
 * The repositories of the sources the stand-ins list, with their ids - the source's name, {@code fixture}, in front
 * of the repository's name.
 * <p>
 * The organisation of the stand-in for the GitHub API ({@link GitHubStub}): two to index, one without any commit, and
 * one each that is left out - archived, a fork, excluded by the source's pattern {@code *infra*}, and one whose id a
 * configured repository already has.
 * <p>
 * The project of the stand-in for the Bitbucket server ({@link BitbucketStub}): one to index, and one each that is
 * left out - archived, one that cannot be cloned (offline), and one whose id a repository of the organisation, listed
 * first, already has.
 */
public final class DiscoveryFixtures {

    /** Its name has a dot and capitals: its id is {@value #SERVICE}. */
    public static final String SERVICE_NAME = "Discovered.Service";
    public static final String SERVICE = "fixture-discovered-service";
    /** A repository the removal tests take away from the listing. */
    public static final String REMOVABLE_NAME = "Removable_Repo";
    public static final String REMOVABLE = "fixture-removable-repo";
    /** Created on GitHub, nothing pushed yet. */
    public static final String EMPTY_NAME = "discovered-empty";
    public static final String EMPTY = "fixture-discovered-empty";
    /** Gives the id of a configured repository, {@link Fixtures#DOCS}. */
    public static final String CONFIGURED_NAME = "docs";
    /** Archived: left out. */
    public static final String ARCHIVED_NAME = "old-greenhouse";

    /** The repository of the Bitbucket project to index. */
    public static final String LEDGER_NAME = "orchard-ledger";
    public static final String LEDGER = "fixture-orchard-ledger";
    /** Gives the id of the organisation's {@link #SERVICE}. */
    public static final String COPY_NAME = "discovered.service";
    /** Its state is {@code OFFLINE}: it cannot be cloned. */
    public static final String OFFLINE_NAME = "orchard-offline";

    public static final FixtureRepository SERVICE_REPOSITORY = service();
    public static final FixtureRepository REMOVABLE_REPOSITORY = removable();
    public static final FixtureRepository EMPTY_REPOSITORY = FixtureRepository.create(EMPTY);
    public static final FixtureRepository LEDGER_REPOSITORY = ledger();

    public static final List<GitHubStub.Listed> LISTED_ON_GITHUB = List.of(
            new GitHubStub.Listed(SERVICE_NAME, SERVICE_REPOSITORY.uri(), false, false),
            new GitHubStub.Listed(REMOVABLE_NAME, REMOVABLE_REPOSITORY.uri(), false, false),
            new GitHubStub.Listed(EMPTY_NAME, EMPTY_REPOSITORY.uri(), false, false),
            new GitHubStub.Listed(ARCHIVED_NAME, SERVICE_REPOSITORY.uri(), true, false),
            new GitHubStub.Listed("greenhouse-copy", SERVICE_REPOSITORY.uri(), false, true),
            new GitHubStub.Listed("greenhouse-Infra-config", SERVICE_REPOSITORY.uri(), false, false),
            new GitHubStub.Listed(CONFIGURED_NAME, SERVICE_REPOSITORY.uri(), false, false));

    public static final List<BitbucketStub.Listed> LISTED_ON_BITBUCKET = List.of(
            new BitbucketStub.Listed(LEDGER_NAME, LEDGER_REPOSITORY.uri(), "AVAILABLE", false),
            new BitbucketStub.Listed(COPY_NAME, SERVICE_REPOSITORY.uri(), "AVAILABLE", false),
            new BitbucketStub.Listed("orchard-archive", LEDGER_REPOSITORY.uri(), "AVAILABLE", true),
            new BitbucketStub.Listed(OFFLINE_NAME, LEDGER_REPOSITORY.uri(), "OFFLINE", false));

    private DiscoveryFixtures() {
    }

    private static FixtureRepository service() {
        FixtureRepository repository = FixtureRepository.create(SERVICE);
        repository.write("README.md", """
                # Greenhouse telemetry

                The discovered service collects the humidity readings of the greenhouse sensors.
                """);
        repository.commit("greenhouse telemetry");
        return repository;
    }

    private static FixtureRepository removable() {
        FixtureRepository repository = FixtureRepository.create(REMOVABLE);
        repository.write("README.md", """
                # Beehive scales

                Weighs the beehives every hour, so that the beekeeper knows when the honey is ready.
                """)
                .write("src/main/java/ch/example/bees/HiveScale.java", """
                        package ch.example.bees;

                        class HiveScale {
                            double weigh() {
                                return 42.0;
                            }
                        }
                        """);
        repository.commit("beehive scales");
        return repository;
    }

    private static FixtureRepository ledger() {
        FixtureRepository repository = FixtureRepository.create(LEDGER);
        repository.write("README.md", """
                # Orchard ledger

                Records the apple harvest of every orchard row, crate by crate, kept on a Bitbucket server.
                """);
        repository.commit("orchard ledger");
        return repository;
    }
}
