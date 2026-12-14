package ch.admin.bit.jeap.context.domain.catalog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class RepositoryIdsTest {

    @ParameterizedTest
    @CsvSource({
            "wvs-communication-scs, wvs-communication-scs",
            "Foo_Bar.js, foo-bar-js",
            "jEAP--Messaging, jeap-messaging",
            "_leading.and.trailing_, leading-and-trailing",
            "Team.Infra__Config, team-infra-config",
            "R2D2, r2d2"})
    void theId_isTheNameAsALowerCaseSlug(String name, String id) {
        assertThat(RepositoryIds.of("", name)).contains(id);
    }

    @Test
    void thePrefix_goesInFront() {
        assertThat(RepositoryIds.of("wvs-", "Portal")).contains("wvs-portal");
        assertThat(RepositoryIds.of(null, "Portal")).contains("portal");
    }

    @Test
    void theSlugOfASourceName_isTheDefaultPrefix() {
        assertThat(RepositoryIds.slug("Example-Services")).isEqualTo("example-services");
        assertThat(RepositoryIds.slug("BIT_JME")).isEqualTo("bit-jme");
        assertThat(RepositoryIds.slug("~")).isEmpty();
    }

    @Test
    void aNameWithoutLetterOrDigit_givesNoId() {
        assertThat(RepositoryIds.of("wvs-", "_.-")).isEmpty();
    }

    @Test
    void namePatterns_matchTheWholeName_ignoringCase() {
        assertThat(RepositoryIds.namePattern("*infra*").matcher("wvs-Infra-config").matches()).isTrue();
        assertThat(RepositoryIds.namePattern("*infra*").matcher("wvs-portal").matches()).isFalse();
        assertThat(RepositoryIds.namePattern("infra").matcher("wvs-infra").matches()).isFalse();
        assertThat(RepositoryIds.namePattern("wvs-?").matcher("WVS-a").matches()).isTrue();
        assertThat(RepositoryIds.namePattern("{wvs,wvsfe}-*").matcher("wvsfe-ui").matches()).isTrue();
        assertThat(RepositoryIds.namePattern("{wvs,wvsfe}-*").matcher("chartera-ui").matches()).isFalse();
        // a dot is a dot, not a regular expression
        assertThat(RepositoryIds.namePattern("a.b").matcher("axb").matches()).isFalse();
    }

    @Test
    void anUnbalancedPattern_isRejected() {
        assertThatIllegalArgumentException().isThrownBy(() -> RepositoryIds.namePattern("{wvs,wvsfe-*"))
                .withMessageContaining("does not close its braces");
    }
}
