package ch.admin.bit.jeap.context.domain.ingest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class IdentifierTermsTest {

    @Test
    void splitsCamelCaseAndPascalCase_andKeepsTheWholeIdentifier() {
        assertThat(IdentifierTerms.of("HybridSearchService findOrderById"))
                .containsExactly("hybridsearchservice", "hybrid", "search", "service", "findorderbyid", "find",
                        "order", "by", "id");
    }

    @Test
    void splitsAcronymsDigitsUnderscoresAndDots() {
        assertThat(IdentifierTerms.of("parseHTTPResponse")).contains("parsehttpresponse", "parse", "http", "response");
        assertThat(IdentifierTerms.of("utf8Decoder")).contains("utf8decoder", "utf", "decoder");
        assertThat(IdentifierTerms.of("MAX_FILE_SIZE")).containsExactly("max", "file", "size", "maxfilesize");
        assertThat(IdentifierTerms.of("spring.datasource.url"))
                .containsExactly("spring", "datasource", "url", "springdatasourceurl");
        assertThat(IdentifierTerms.of("ch.admin.bit.jeap")).containsExactly("ch", "admin", "bit", "jeap",
                "chadminbitjeap");
    }

    @Test
    void compounds_getTheirCanonicalForm_dottedNamesAlsoThatOfEachSegment() {
        assertThat(IdentifierTerms.of("jeap.datasource.aws.failover-retry.enabled: true")).contains(
                "jeap", "datasource", "aws", "failover", "retry", "enabled",
                "jeapdatasourceawsfailoverretryenabled", "failoverretry");
        assertThat(IdentifierTerms.of("ENV JAVA_TOOL_OPTIONS=-Xmx1g")).contains("javatooloptions");
        assertThat(IdentifierTerms.of("<artifactId>jeap-spring-boot-tx</artifactId>")).contains("jeapspringboottx");
        assertThat(IdentifierTerms.of("see application.yml")).contains("application", "yml", "applicationyml");
    }

    @Test
    void everySpellingOfAName_givesTheSameCanonicalForm() {
        for (String spelling : new String[]{"KeyReferenceCryptoService", "keyReferenceCryptoService",
                "key_reference_crypto_service", "KEY_REFERENCE_CRYPTO_SERVICE", "key-reference-crypto-service",
                "key.reference.crypto.service"}) {
            assertThat(IdentifierTerms.of(spelling)).as(spelling).contains("keyreferencecryptoservice");
            assertThat(IdentifierTerms.identifiers(spelling)).as(spelling).containsExactly("keyreferencecryptoservice");
        }
        // a lower-case spelling is one word: it matches the canonical form as a term, not as an identifier
        assertThat(IdentifierTerms.forQuery("keyreferencecryptoservice")).containsExactly("keyreferencecryptoservice");
    }

    @Test
    void queryTerms_dropStopWords() {
        assertThat(IdentifierTerms.forQuery("Where is the REST endpoint for orders implemented?"))
                .containsExactly("rest", "endpoint", "orders", "implemented");
    }

    @Test
    void termsAreSafeAsTsQueryOperands() {
        assertThat(IdentifierTerms.forQuery("a' | b & !c :* (d) <-> 'e' x-y.z_w a/b.yml"))
                .allSatisfy(term -> assertThat(term).matches("[\\p{L}\\p{N}]+"));
        assertThat(IdentifierTerms.identifiers("a' | b & !c :* (d) <-> 'e' failover-retry Foo.Bar_baz"))
                .isNotEmpty()
                .allSatisfy(term -> assertThat(term).matches("[\\p{L}\\p{N}]+"));
    }

    @Test
    void identifiers_areTheCompoundTokensOfAQuery() {
        assertThat(IdentifierTerms.identifiers("Where is KeyReferenceCryptoService used by the orders module?"))
                .containsExactly("keyreferencecryptoservice");
        assertThat(IdentifierTerms.identifiers("findOrderById utf8Decoder plain words")).containsExactly(
                "findorderbyid", "utf8decoder");
        assertThat(IdentifierTerms.identifiers("how are orders deployed")).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "KeyReferenceCryptoService, keyreferencecryptoservice",
            "utf8Decoder, utf8decoder",
            "JAVA_TOOL_OPTIONS, javatooloptions",
            "jeap_db_transaction_readreplica, jeapdbtransactionreadreplica",
            "jeap-spring-boot-tx, jeapspringboottx",
            "failover-retry, failoverretry",
            "JeapOAuth2RestClientBuilderFactory, jeapoauth2restclientbuilderfactory",
            "XMLHttpRequest, xmlhttprequest",
            "S3_BUCKET, s3bucket"})
    void compounds_areIdentifiers(String token, String canonical) {
        assertThat(IdentifierTerms.identifiers("find " + token + " please")).containsExactly(canonical);
    }

    @Test
    void dottedNames_areIdentifiers_andTheirCompoundSegments_areSegments() {
        assertThat(IdentifierTerms.identifiers("jeap.datasource.aws.failover-retry.enabled"))
                .containsExactly("jeapdatasourceawsfailoverretryenabled");
        assertThat(IdentifierTerms.segments("jeap.datasource.aws.failover-retry.enabled"))
                .containsExactly("failoverretry");
        assertThat(IdentifierTerms.segments("jeap.messaging.sequential-inbox.config-location"))
                .containsExactly("sequentialinbox", "configlocation");
        // a compound without dots has no segments, and a segment that is also a whole identifier is an identifier
        assertThat(IdentifierTerms.segments("KeyReferenceCryptoService failover-retry")).isEmpty();
        assertThat(IdentifierTerms.segments("failover-retry jeap.failover-retry.enabled")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"jEAP", "iOS", "S3", "H2", "OAuth2", "log4j", "e.g.", "i.e.", "getX", "V1_3_0", "41.31.0",
            "x-y", "jeap_db_transaction_x", "plain", "Kafka"})
    void wordsAndCompoundsWithAOneCharacterPart_areNoIdentifiers(String token) {
        assertThat(IdentifierTerms.identifiers("How do I use " + token + " here?")).isEmpty();
    }

    @Test
    void partsOfACompound_keepASingleLetterWithTheWordAfterIt() {
        assertThat(IdentifierTerms.parts("JeapOAuth2RestClient")).containsExactly("Jeap", "OAuth2", "Rest", "Client");
        assertThat(IdentifierTerms.parts("jEAP")).containsExactly("jEAP");
        assertThat(IdentifierTerms.parts("failover-retry.enabled")).containsExactly("failover", "retry", "enabled");
    }

    @Test
    void aWordWithoutBoundaries_isAFileStemWord_whenItIsTheWholeQuery() {
        assertThat(IdentifierTerms.fileStemWords("keyreferencecryptoservice")).containsExactly(
                "keyreferencecryptoservice");
        assertThat(IdentifierTerms.fileStemWords("  Dockerfile? ")).containsExactly("dockerfile");
        assertThat(IdentifierTerms.fileStemWords("KEYREFERENCECRYPTOSERVICE")).containsExactly(
                "keyreferencecryptoservice");
        // a stop word is never a file's name, even alone
        assertThat(IdentifierTerms.fileStemWords("the")).isEmpty();
        assertThat(IdentifierTerms.fileStemWords("x")).isEmpty();
    }

    @Test
    void aWordWithoutBoundaries_isAFileStemWord_withinALongerQuery_onlyFromSixteenCharacters() {
        assertThat(IdentifierTerms.fileStemWords("where is keyreferencecryptoservice used"))
                .containsExactly("keyreferencecryptoservice");
        assertThat(IdentifierTerms.fileStemWords("how is the outbox configured")).isEmpty();
        assertThat(IdentifierTerms.fileStemWords("find abcdefghijklmno and abcdefghijklmnop"))
                .containsExactly("abcdefghijklmnop");
    }

    @ParameterizedTest
    @ValueSource(strings = {"KeyReferenceCryptoService", "key_reference_crypto_service", "jeap-spring-boot-tx",
            "application.yml", "jEAP", "OAuth2", "log4j", "S3"})
    void identifiersFileNamesAndWordsWithABoundary_areNoFileStemWords(String query) {
        assertThat(IdentifierTerms.fileStemWords(query)).isEmpty();
    }

    @Test
    void fileStemWords_areSafeAsTerms() {
        assertThat(IdentifierTerms.fileStemWords("a' | b & !c :* (d) <-> 'e' averyveryverylongword|x"))
                .containsExactly("averyveryverylongword")
                .allSatisfy(term -> assertThat(term).matches("[\\p{L}\\p{N}]+"));
    }

    @Test
    void fileNames_areDottedTokensWithAKnownExtension() {
        assertThat(IdentifierTerms.fileNames("Where is application.yml or pom.xml? Not in spring.datasource.url."))
                .containsExactly("application.yml", "pom.xml");
        assertThat(IdentifierTerms.fileNames("KeyReferenceCryptoService.java")).containsExactly(
                "keyreferencecryptoservice.java");
        // a file name is matched as a file name; the identifier in it is one of its segments
        assertThat(IdentifierTerms.identifiers("application.yml KeyReferenceCryptoService.java")).isEmpty();
        assertThat(IdentifierTerms.segments("application.yml KeyReferenceCryptoService.java"))
                .containsExactly("keyreferencecryptoservice");
    }

    @Test
    void pathSuffixes_arePathsOfAtLeastTwoSegments() {
        assertThat(IdentifierTerms.pathSuffixes("What is in src/main/resources/application.yml?"))
                .containsExactly("src/main/resources/application.yml");
        assertThat(IdentifierTerms.pathSuffixes("See ./docs/Jeap-Spring-Boot-TX.md."))
                .containsExactly("docs/jeap-spring-boot-tx.md");
        assertThat(IdentifierTerms.pathSuffixes("a/b/../c and plain words and and/or")).containsExactly("and/or");
        assertThat(IdentifierTerms.pathSuffixes("no path; 100% /etc/ ' OR 1=1 --")).isEmpty();
    }

    @Test
    void fileStem_isTheCanonicalFormOfTheNameWithoutDirectoryAndExtension() {
        assertThat(IdentifierTerms.fileStem("src/main/java/ch/admin/KeyReferenceCryptoService.java"))
                .isEqualTo("keyreferencecryptoservice");
        assertThat(IdentifierTerms.fileStem("docs/jeap-spring-boot-tx.md")).isEqualTo("jeapspringboottx");
        assertThat(IdentifierTerms.fileStem("Dockerfile")).isEqualTo("dockerfile");
        assertThat(IdentifierTerms.fileStem("config/.gitignore")).isEmpty();
        assertThat(IdentifierTerms.fileStem("app.config.json")).isEqualTo("appconfig");
    }
}
