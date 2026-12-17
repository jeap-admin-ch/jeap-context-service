package ch.admin.bit.jeap.context.domain;

import ch.admin.bit.jeap.context.domain.ingest.FilePolicy;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.unit.DataSize;

import java.time.Duration;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class IndexingPropertiesTest {

    @Configuration
    @EnableConfigurationProperties(IndexingProperties.class)
    static class Config {
    }

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(Config.class);

    @Test
    void bindsTheConfiguredRepositories() {
        contextRunner
                .withPropertyValues(
                        "jeap.context.repositories[0].id=jeap-messaging",
                        "jeap.context.repositories[0].uri=https://github.com/jeap-admin-ch/jeap-messaging.git",
                        "jeap.context.repositories[0].branch=main",
                        "jeap.context.repositories[0].exclude-patterns[0]=docs/**",
                        "jeap.context.repositories[0].include-patterns[0]=**/*.css")
                .run(context -> assertThat(context.getBean(IndexingProperties.class).repositories())
                        .containsExactly(new IndexingProperties.Repository("jeap-messaging",
                                "https://github.com/jeap-admin-ch/jeap-messaging.git", "main", List.of("docs/**"), null,
                                List.of("**/*.css"), "default")));
    }

    @Test
    void withoutPatterns_appliesTheDefaultLists() {
        contextRunner.run(context -> {
            IndexingProperties.Indexing indexing = context.getBean(IndexingProperties.class).indexing();
            assertThat(indexing.includePatterns()).isEqualTo(FilePolicy.DEFAULT_INCLUDE_PATTERNS);
            assertThat(indexing.excludePatterns()).isEqualTo(FilePolicy.DEFAULT_EXCLUDE_PATTERNS);
        });
    }

    @Test
    void configuredPatterns_replaceTheDefaultLists() {
        contextRunner
                .withPropertyValues(
                        "jeap.context.indexing.include-patterns[0]=**/*.java",
                        "jeap.context.indexing.include-patterns[1]=**/*.md",
                        "jeap.context.indexing.exclude-patterns[0]=legacy/**")
                .run(context -> {
                    IndexingProperties.Indexing indexing = context.getBean(IndexingProperties.class).indexing();
                    assertThat(indexing.includePatterns()).containsExactly("**/*.java", "**/*.md");
                    assertThat(indexing.excludePatterns()).containsExactly("legacy/**");
                });
    }

    @Test
    void emptyIncludeList_failsTheStartup() {
        contextRunner
                .withPropertyValues("jeap.context.indexing.include-patterns=")
                .run(context -> assertThat(context).getFailure()
                        .rootCause().hasMessageContaining("include-patterns must not be empty"));
    }

    @Test
    void invalidGlob_failsTheStartup() {
        contextRunner
                .withPropertyValues("jeap.context.indexing.exclude-patterns[0]=**/*.{json,yml")
                .run(context -> assertThat(context).getFailure()
                        .rootCause().hasMessageContaining("does not close its braces"));
        contextRunner
                .withPropertyValues(
                        "jeap.context.repositories[0].id=repo",
                        "jeap.context.repositories[0].uri=https://github.com/org/repo.git",
                        "jeap.context.repositories[0].include-patterns[0]=docs/}")
                .run(context -> assertThat(context).getFailure()
                        .hasStackTraceContaining("jeap.context.repositories[repo].include-patterns"));
    }

    @Test
    void withoutConfiguration_appliesTheDefaults() {
        contextRunner.run(context -> {
            IndexingProperties properties = context.getBean(IndexingProperties.class);
            assertThat(properties.repositories()).isEmpty();
            assertThat(properties.indexing().maxFileSize()).isEqualTo(DataSize.ofMegabytes(1));
            assertThat(properties.indexing().chunkSize()).isEqualTo(700);
            assertThat(properties.indexing().leaseTimeout()).isEqualTo(Duration.ofHours(2));
            assertThat(properties.indexing().embeddingBatchSize()).isEqualTo(32);
            assertThat(properties.indexing().limits().maxFiles()).isEqualTo(25000);
            assertThat(properties.indexing().limits().maxCloneSize()).isEqualTo(DataSize.ofMegabytes(500));
            assertThat(properties.indexing().limits().maxIndexedSize()).isEqualTo(DataSize.ofMegabytes(250));
            assertThat(properties.indexing().limits().maxChunks()).isEqualTo(250000);
            assertThat(properties.search().maxLimit()).isEqualTo(50);
            assertThat(properties.search().commonTermPercent()).isEqualTo(10);
            assertThat(properties.search().maxLexicalTerms()).isEqualTo(12);
            assertThat(properties.indexing().schedule()).isEqualTo("0 17 23 * * *");
            assertThat(properties.indexing().scheduleZone()).isEqualTo(ZoneId.of("Europe/Zurich"));
            assertThat(properties.indexing().scheduled()).isTrue();
        });
    }

    @Test
    void invalidSearchSettings_failTheStartup() {
        for (String invalid : new String[]{"jeap.context.search.common-term-percent=0",
                "jeap.context.search.common-term-percent=101", "jeap.context.search.max-lexical-terms=0",
                "jeap.context.search.typo-max-word-chunks=-1", "jeap.context.search.typo-max-word-chunks=21",
                "jeap.context.search.typo-min-frequency-ratio=1"}) {
            contextRunner
                    .withPropertyValues(invalid)
                    .run(context -> assertThat(context).as(invalid).hasFailed());
        }
        contextRunner
                .withPropertyValues("jeap.context.search.common-term-percent=100")
                .run(context -> assertThat(context.getBean(IndexingProperties.class).search().commonTermPercent())
                        .isEqualTo(100));
        contextRunner.run(context -> {
            IndexingProperties.Search search = context.getBean(IndexingProperties.class).search();
            assertThat(search.typoMaxWordChunks()).isEqualTo(3);
            assertThat(search.typoMinFrequencyRatio()).isEqualTo(20);
        });
    }

    @Test
    void scheduleDash_switchesTheScheduleOff() {
        contextRunner
                .withPropertyValues("jeap.context.indexing.schedule=-")
                .run(context -> assertThat(context.getBean(IndexingProperties.class).indexing().scheduled()).isFalse());
    }

    @Test
    void scheduleAndZone_areBound() {
        contextRunner
                .withPropertyValues("jeap.context.indexing.schedule=0 30 2 * * MON-FRI",
                        "jeap.context.indexing.schedule-zone=UTC")
                .run(context -> {
                    IndexingProperties.Indexing indexing = context.getBean(IndexingProperties.class).indexing();
                    assertThat(indexing.schedule()).isEqualTo("0 30 2 * * MON-FRI");
                    assertThat(indexing.scheduleZone()).isEqualTo(ZoneId.of("UTC"));
                });
    }

    @Test
    void invalidSchedule_failsTheStartup() {
        contextRunner
                .withPropertyValues("jeap.context.indexing.schedule=0 17 23 * *")
                .run(context -> assertThat(context).getFailure()
                        .rootCause().hasMessageContaining("'0 17 23 * *' is not a valid cron expression"));
    }

    @Test
    void invalidScheduleZone_failsTheStartup() {
        contextRunner
                .withPropertyValues("jeap.context.indexing.schedule-zone=Europe/Nowhere")
                .run(context -> assertThat(context).getFailure()
                        .hasStackTraceContaining("jeap.context.indexing.schedule-zone"));
    }

    @Test
    void duplicateId_failsTheStartup() {
        contextRunner
                .withPropertyValues(
                        "jeap.context.repositories[0].id=jeap-messaging",
                        "jeap.context.repositories[0].uri=https://github.com/jeap-admin-ch/jeap-messaging.git",
                        "jeap.context.repositories[1].id=jeap-messaging",
                        "jeap.context.repositories[1].uri=https://github.com/jeap-admin-ch/other.git")
                .run(context -> assertThat(context).getFailure()
                        .rootCause().hasMessageContaining("'jeap-messaging' is configured more than once"));
    }

    @Test
    void uriWithCredentials_failsTheStartup() {
        contextRunner
                .withPropertyValues(
                        "jeap.context.repositories[0].id=secret",
                        "jeap.context.repositories[0].uri=https://user:token@github.com/org/secret.git")
                .run(context -> assertThat(context).getFailure()
                        .rootCause().hasMessageContaining("must not contain credentials"));
    }

    @Test
    void idThatIsNoSlug_failsTheStartup() {
        contextRunner
                .withPropertyValues(
                        "jeap.context.repositories[0].id=Not A Slug",
                        "jeap.context.repositories[0].uri=https://github.com/org/repo.git")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void bindsTheSources_withTheirDefaults() {
        contextRunner
                .withPropertyValues(
                        "jeap.context.sources[0].github-organisation=Example-Services",
                        "jeap.context.sources[0].credentials=sample-app",
                        "jeap.context.sources[0].exclude-repositories[0]=*infra*",
                        "jeap.context.sources[0].id-prefix=shop-",
                        "jeap.context.sources[0].include-patterns[0]=**/*.xsd",
                        "jeap.context.sources[1].github-organisation=jeap-admin-ch",
                        "jeap.context.sources[1].include-archived=true")
                .run(context -> {
                    List<IndexingProperties.Source> sources = context.getBean(IndexingProperties.class).sources();
                    assertThat(sources).containsExactly(
                            new IndexingProperties.Source("Example-Services", null, "sample-app", null, List.of(),
                                    List.of("*infra*"), false, false, "shop-", List.of("**/*.xsd"), List.of(), "default"),
                            new IndexingProperties.Source("jeap-admin-ch", null, null, null, List.of(), List.of(),
                                    true, false, "jeap-admin-ch-", List.of(), List.of(), "default"));
                    assertThat(sources.getFirst().key()).isEqualTo("github:Example-Services");
                    assertThat(sources.getFirst().kind()).isEqualTo(IndexingProperties.Source.Kind.GITHUB);
                    assertThat(sources.getFirst().name()).isEqualTo("Example-Services");
                    assertThat(context.getBean(IndexingProperties.class).indexing().removalGrace())
                            .isEqualTo(Duration.ofMinutes(15));
                });
    }

    @Test
    void bindsABitbucketProject() {
        contextRunner
                .withPropertyValues(
                        "jeap.context.sources[0].bitbucket-project=JEAP",
                        "jeap.context.sources[0].credentials=bitbucket-jeap",
                        "jeap.context.sources[0].exclude-repositories[0]=*infra*",
                        "jeap.context.sources[1].bitbucket-project=BIT_JME",
                        "jeap.context.sources[1].api-url=https://bitbucket.example.org")
                .run(context -> {
                    List<IndexingProperties.Source> sources = context.getBean(IndexingProperties.class).sources();
                    assertThat(sources).extracting(IndexingProperties.Source::key)
                            .containsExactly("bitbucket:JEAP", "bitbucket:BIT_JME");
                    assertThat(sources).extracting(IndexingProperties.Source::kind)
                            .containsOnly(IndexingProperties.Source.Kind.BITBUCKET);
                    assertThat(sources).extracting(IndexingProperties.Source::name).containsExactly("JEAP", "BIT_JME");
                    assertThat(sources).extracting(IndexingProperties.Source::idPrefix)
                            .containsExactly("jeap-", "bit-jme-");
                    assertThat(sources.getFirst().excludeRepositories()).containsExactly("*infra*");
                });
    }

    @Test
    void aSourceWithoutOrganisationOrProject_failsTheStartup() {
        contextRunner
                .withPropertyValues("jeap.context.sources[0].credentials=sample-app")
                .run(context -> assertThat(context).getFailure()
                        .rootCause().hasMessageContaining("needs a github-organisation or a bitbucket-project"));
    }

    @Test
    void aSourceWithOrganisationAndProject_failsTheStartup() {
        contextRunner
                .withPropertyValues(
                        "jeap.context.sources[0].github-organisation=Example-Services",
                        "jeap.context.sources[0].bitbucket-project=SHOP")
                .run(context -> assertThat(context).getFailure()
                        .rootCause().hasMessageContaining("must name only one of them"));
    }

    @Test
    void aBitbucketProjectWithoutCredentialsOrApiUrl_failsTheStartup() {
        contextRunner
                .withPropertyValues("jeap.context.sources[0].bitbucket-project=JEAP")
                .run(context -> assertThat(context).getFailure()
                        .rootCause().hasMessageContaining("jeap.context.sources[bitbucket:JEAP] needs credentials "
                                + "(of the type bitbucket-token) or an api-url"));
    }

    @Test
    void anOrganisationConfiguredTwice_inAnyCase_failsTheStartup() {
        contextRunner
                .withPropertyValues(
                        "jeap.context.sources[0].github-organisation=Example-Services",
                        "jeap.context.sources[1].github-organisation=example-services")
                .run(context -> assertThat(context).getFailure()
                        .rootCause().hasMessageContaining("The source 'github:example-services' is configured more than once "
                                + "in jeap.context.sources"));
    }

    @Test
    void aProjectConfiguredTwice_inAnyCase_failsTheStartup_butAnOrganisationOfTheSameNameDoesNot() {
        contextRunner
                .withPropertyValues(
                        "jeap.context.sources[0].bitbucket-project=JEAP",
                        "jeap.context.sources[0].api-url=https://bitbucket.example.org",
                        "jeap.context.sources[1].bitbucket-project=jeap",
                        "jeap.context.sources[1].api-url=https://bitbucket.example.org")
                .run(context -> assertThat(context).getFailure()
                        .rootCause().hasMessageContaining("The source 'bitbucket:jeap' is configured more than once"));
        contextRunner
                .withPropertyValues(
                        "jeap.context.sources[0].bitbucket-project=JEAP",
                        "jeap.context.sources[0].api-url=https://bitbucket.example.org",
                        "jeap.context.sources[0].id-prefix=jeap-bitbucket",
                        "jeap.context.sources[1].github-organisation=jeap")
                .run(context -> assertThat(context.getBean(IndexingProperties.class).sources()).hasSize(2));
    }

    @Test
    void anInvalidRepositoryPattern_failsTheStartup() {
        contextRunner
                .withPropertyValues(
                        "jeap.context.sources[0].github-organisation=Example-Services",
                        "jeap.context.sources[0].exclude-repositories[0]={infra")
                .run(context -> assertThat(context).getFailure()
                        .hasStackTraceContaining("jeap.context.sources[github:Example-Services].exclude-repositories: "
                                + "The glob "
                                + "pattern '{infra' does not close its braces"));
    }

    @Test
    void anIdPrefixThatIsNoSlug_failsTheStartup() {
        contextRunner
                .withPropertyValues(
                        "jeap.context.sources[0].github-organisation=Example-Services",
                        "jeap.context.sources[0].id-prefix=SHOP_")
                .run(context -> assertThat(context).getFailure()
                        .rootCause().hasMessageContaining("id-prefix 'SHOP_' must be a non-empty lower-case slug"));
        contextRunner
                .withPropertyValues(
                        "jeap.context.sources[0].github-organisation=Example-Services",
                        "jeap.context.sources[0].id-prefix=")
                .run(context -> assertThat(context).getFailure()
                        .rootCause().hasMessageContaining("id-prefix '' must be a non-empty lower-case slug"));
    }

    @Test
    void theIdPrefix_isTheSourcesName_unlessConfigured_alwaysEndingWithADash() {
        contextRunner
                .withPropertyValues(
                        "jeap.context.sources[0].github-organisation=Example-Services",
                        "jeap.context.sources[1].github-organisation=Example-Frontend",
                        "jeap.context.sources[1].id-prefix=shopfe",
                        "jeap.context.sources[2].github-organisation=Example-Orders",
                        "jeap.context.sources[2].id-prefix=billing-")
                .run(context -> assertThat(context.getBean(IndexingProperties.class).sources())
                        .extracting(IndexingProperties.Source::idPrefix)
                        .containsExactly("example-services-", "shopfe-", "billing-"));
    }

    @Test
    void anApiUrlWithCredentials_failsTheStartup() {
        contextRunner
                .withPropertyValues(
                        "jeap.context.sources[0].github-organisation=Example-Services",
                        "jeap.context.sources[0].api-url=https://user:secret@github.example.ch/api/v3")
                .run(context -> assertThat(context).getFailure()
                        .rootCause().hasMessageContaining("api-url must be an http(s) URL without credentials"));
    }

    @Test
    void removalGrace_canBeSet_butNotNegative() {
        contextRunner
                .withPropertyValues("jeap.context.indexing.removal-grace=3d")
                .run(context -> assertThat(context.getBean(IndexingProperties.class).indexing().removalGrace())
                        .isEqualTo(Duration.ofDays(3)));
        contextRunner
                .withPropertyValues("jeap.context.indexing.removal-grace=-1h")
                .run(context -> assertThat(context).getFailure()
                        .rootCause().hasMessageContaining("removal-grace must not be negative"));
    }

    @Test
    void nonPositiveSizeLimits_failTheStartup() {
        for (String property : List.of(
                "jeap.context.indexing.max-file-size",
                "jeap.context.indexing.limits.max-clone-size",
                "jeap.context.indexing.limits.max-indexed-size")) {
            for (String value : List.of("0B", "-1B")) {
                contextRunner
                        .withPropertyValues(property + "=" + value)
                        .run(context -> assertThat(context).as(property + "=" + value).getFailure()
                                .rootCause().hasMessage(property + " must be greater than zero"));
            }
        }
    }
}
