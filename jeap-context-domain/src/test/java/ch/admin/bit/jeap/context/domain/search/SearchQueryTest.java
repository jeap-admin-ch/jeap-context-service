package ch.admin.bit.jeap.context.domain.search;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SearchQueryTest {

    private static final List<String> REPOSITORIES = List.of("jme-crypto-example", "jeap-crypto", "jeap", "jme");

    @Test
    void aRepositoryId_isNoIdentifierNorTerm_butARepositoryToSearch() {
        SearchQuery query = SearchQuery.parse("how does jme-crypto-example encrypt objects it stores in S3",
                REPOSITORIES);

        assertThat(query.repositories()).containsExactly("jme-crypto-example");
        assertThat(query.named().identifiers()).isEmpty();
        assertThat(query.named().isEmpty()).isTrue();
        assertThat(query.lexicalTerms()).containsExactly("encrypt", "objects", "stores", "s3")
                .doesNotContain("jme", "crypto", "example", "jmecryptoexample");
    }

    @Test
    void aRepositoryId_isRecognisedInAnySpelling_ofItsCase_butNotWhenItIsOneWord_orPartOfAPath() {
        assertThat(SearchQuery.parse("JEAP-Crypto column encryption", REPOSITORIES).repositories())
                .containsExactly("jeap-crypto");
        // a one-word id is a word of the question
        SearchQuery product = SearchQuery.parse("How do I configure the outbox in jEAP?", REPOSITORIES);
        assertThat(product.repositories()).isEmpty();
        assertThat(product.lexicalTerms()).contains("jeap");
        // part of a path, the id stays part of it
        SearchQuery path = SearchQuery.parse("jeap-crypto/docs/configuration.md", REPOSITORIES);
        assertThat(path.repositories()).isEmpty();
        assertThat(path.named().pathSuffixes()).containsExactly("jeap-crypto/docs/configuration.md");
        // an id that is not configured is an identifier like any other
        assertThat(SearchQuery.parse("jeap-spring-boot-tx", REPOSITORIES).named().identifiers())
                .containsExactly("jeapspringboottx");
    }

    @Test
    void aQuotedPlaceholderValue_inASentence_isATermOnly() {
        SearchQuery query = SearchQuery.parse("There is no client registration with id 'task-service' configured.",
                REPOSITORIES);

        assertThat(query.sentence()).isTrue();
        assertThat(query.named().isEmpty()).isTrue();
        assertThat(query.lexicalTerms()).contains("task", "service", "taskservice", "registration");
    }

    @Test
    void aQuotedValue_staysAnIdentifier_inAShortQuery_orWhenItIsAKey_orInUpperCase_orUnquoted() {
        assertThat(SearchQuery.parse("'task-service' configured", REPOSITORIES).named().identifiers())
                .containsExactly("taskservice");
        // a configuration key in an error message is what the message is about
        assertThat(SearchQuery.parse("java.lang.IllegalStateException: Expected a Jdbc Url via the property "
                + "'jeap.datasource.url' or a hostname via 'jeap.datasource.aws.hostname'", REPOSITORIES)
                .named().identifiers()).contains("jeapdatasourceurl", "jeapdatasourceawshostname");
        assertThat(SearchQuery.parse("the variable 'JAVA_TOOL_OPTIONS' is set in the Dockerfile", REPOSITORIES)
                .named().identifiers()).containsExactly("javatooloptions");
        assertThat(SearchQuery.parse("where is the task-service client registration configured", REPOSITORIES)
                .named().identifiers()).containsExactly("taskservice");
        // the quotes must match
        assertThat(SearchQuery.parse("where is the 'task-service\" client registration configured", REPOSITORIES)
                .named().identifiers()).containsExactly("taskservice");
    }

    @Test
    void aDottedKey_isAnIdentifier_withItsCompoundSegments() {
        SearchQuery query = SearchQuery.parse("jeap.messaging.sequential-inbox.config-location", REPOSITORIES);

        assertThat(query.sentence()).isFalse();
        assertThat(query.named().identifiers()).containsExactly("jeapmessagingsequentialinboxconfiglocation");
        assertThat(query.named().segments()).containsExactlyInAnyOrder("sequentialinbox", "configlocation");
    }

    @Test
    void sixWords_makeASentence() {
        assertThat(SearchQuery.parse("one two three four five", REPOSITORIES).sentence()).isFalse();
        assertThat(SearchQuery.parse("one two three four five six", REPOSITORIES).sentence()).isTrue();
        // a key is one word
        assertThat(SearchQuery.parse("what does jeap.errorhandling.dead-letter-offset-keep-alive.interval do",
                REPOSITORIES).sentence()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "How do I test that the sequential inbox buffers an event until its predecessor arrived?",
            "unit tests for the outbox",
            "Testing the message listener",
            "integration test with Testcontainers for Kafka",
            "an IT for the archive",
            "SequentialInboxOrPredecessorIT",
            "What does JsonProcessTemplateRepositoryTest check?",
            "@SpringBootTest with a random port",
            "mock the KeyReferenceCryptoService",
            "MockMvc request with a token",
            "WireMock stub for the registry",
            "assert the outbox was relayed",
            "AssertJ assertions on events",
            "a fixture for the archive",
            "JUnit extension for the archive",
            "Mockito spy on the relay",
            "jest config of the frontend",
            "e2e of the order list",
            "Wie teste ich den Outbox-Relay?",
            "src/test/java/ch/example/OrderServiceTest.java"})
    void aQuestionAboutTesting_isRecognised(String query) {
        assertThat(SearchQuery.parse(query, REPOSITORIES).aboutTesting()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "What is a process template in the process context service?",
            "How do I configure the outbox in jEAP?",
            "Is it possible to relay the outbox in a transaction?",
            "the latest version of the contest attestation",
            "the testdatafactory bean",
            "JIT compilation of the relay",
            "ITEM_COUNT of the archive",
            "mocha brewing statistics"})
    void aQuestionNotAboutTesting_isNotTakenForOne(String query) {
        assertThat(SearchQuery.parse(query, REPOSITORIES).aboutTesting()).isFalse();
    }

    @Test
    void aRepositoryIdWithATestingWord_doesNotMakeAQueryAboutTesting() {
        List<String> repositories = List.of("jeap-messaging-test");

        assertThat(SearchQuery.parse("How does jeap-messaging-test start Kafka?", repositories).aboutTesting())
                .isFalse();
        assertThat(SearchQuery.parse("How do I test with jeap-messaging-test?", repositories).aboutTesting())
                .isTrue();
    }
}
