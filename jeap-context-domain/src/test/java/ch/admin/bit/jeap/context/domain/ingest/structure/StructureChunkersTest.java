package ch.admin.bit.jeap.context.domain.ingest.structure;

import ch.admin.bit.jeap.context.domain.ingest.ContentChunker;
import ch.admin.bit.jeap.context.domain.ingest.ContentChunker.Section;
import ch.admin.bit.jeap.context.domain.ingest.GenericTextChunker;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StructureChunkersTest {

    private static List<Section> sections(ContentChunker chunker, String text) {
        return chunker.sections(text, GenericTextChunker.lines(text));
    }

    @Test
    void markdown_sectionsPerHeading_withThePathOfHeadings_ignoringCodeFences() {
        String text = """
                Intro text
                # Deployment
                Overview.
                ## Rolling out to ECS
                Two tasks.
                ```bash
                # not a heading
                ```
                ## Rollback
                Undo.
                # Operations
                """;

        assertThat(sections(new MarkdownChunker(), text)).containsExactly(
                new Section(2, 3, "Deployment", "Deployment", "heading"),
                new Section(4, 8, "Deployment > Rolling out to ECS", "Rolling out to ECS", "heading"),
                new Section(9, 10, "Deployment > Rollback", "Rollback", "heading"),
                new Section(11, 11, "Operations", "Operations", "heading"));
    }

    @Test
    void yaml_sectionsPerKey_dividingLongBlocksByTheirKeys() {
        StringBuilder text = new StringBuilder("server:\n  port: 8080\nspring:\n  datasource:\n    url: jdbc:x\n");
        text.append("  jpa:\n");
        for (int i = 0; i < 45; i++) {
            text.append("    property").append(i).append(": value\n");
        }
        text.append("---\nother: document\n");

        List<Section> sections = sections(new YamlChunker(), text.toString());

        assertThat(sections).extracting(Section::headingPath)
                .startsWith("server", "spring", "spring > datasource", "spring > jpa", "spring > jpa > property0")
                .endsWith("spring > jpa > property44", "other");
        assertThat(sections.get(2)).isEqualTo(new Section(4, 5, "spring > datasource", "datasource", "key"));
    }

    @Test
    void json_sectionsPerTopLevelKey() {
        String text = """
                {
                  "name": "orders-ui",
                  "scripts": {
                    "build": "ng build"
                  },
                  "dependencies": {"a": "1"}
                }
                """;

        assertThat(sections(new JsonChunker(), text)).containsExactly(
                new Section(2, 2, "name", "name", "key"),
                new Section(3, 5, "scripts", "scripts", "key"),
                new Section(6, 6, "dependencies", "dependencies", "key"));
    }

    @Test
    void json_unbalanced_fails() {
        assertThatThrownBy(() -> sections(new JsonChunker(), "{\"a\": [1, 2}")).isInstanceOf(RuntimeException.class);
    }

    @Test
    void dockerfile_sectionsPerStage() {
        String text = """
                ARG VERSION=25
                FROM maven:3 AS build
                RUN mvn package
                FROM eclipse-temurin:25-jre
                COPY --from=build /app.jar /app.jar
                """;

        assertThat(sections(new DockerfileChunker(), text)).containsExactly(
                new Section(2, 3, "stage build", "build", "stage"),
                new Section(4, 5, "stage eclipse-temurin:25-jre", "eclipse-temurin:25-jre", "stage"));
    }

    @Test
    void hcl_sectionsPerTopLevelBlock_withBracesInStringsAndComments() {
        String text = """
                # orders service { not a brace
                resource "aws_ecs_service" "orders" {
                  name = "orders-{service}"
                  lifecycle {
                    ignore_changes = [desired_count]
                  }
                }

                variable "region" {
                  default = "eu-central-2"
                }
                """;

        assertThat(sections(new HclChunker(), text)).containsExactly(
                new Section(2, 7, "resource aws_ecs_service.orders", "aws_ecs_service.orders", "resource"),
                new Section(9, 11, "variable region", "region", "variable"));
    }

    @Test
    void hcl_unclosedBlock_fails() {
        assertThatThrownBy(() -> sections(new HclChunker(), "resource \"a\" \"b\" {\n  x = 1\n"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void css_sectionsPerRule() {
        String text = """
                @import 'base.css';
                /* list { */
                .order-list,
                .order-table {
                  color: darkslategray;
                }
                @media (max-width: 600px) {
                  .order-list { display: none; }
                }
                """;

        assertThat(sections(new CssChunker(), text)).containsExactly(
                new Section(3, 6, ".order-list, .order-table", ".order-list, .order-table", "rule"),
                new Section(7, 9, "@media (max-width: 600px)", "@media (max-width: 600px)", "at-rule"));
    }

    @Test
    void xml_sectionsPerChildOfTheRoot() {
        String text = """
                <?xml version="1.0"?>
                <project>
                  <artifactId>orders</artifactId>
                  <dependencies>
                    <dependency>
                      <artifactId>spring</artifactId>
                    </dependency>
                  </dependencies>
                </project>
                """;

        assertThat(sections(new XmlChunker(), text)).containsExactly(
                new Section(3, 3, "project > artifactId", "artifactId", "element"),
                new Section(4, 8, "project > dependencies", "dependencies", "element"));
    }

    @Test
    void xml_withADoctypeAndAnExternalEntity_resolvesNothing() {
        // DTD support is off: the doctype is skipped and the entity stays a reference - nothing is fetched or read
        String text = """
                <?xml version="1.0"?>
                <!DOCTYPE project [<!ENTITY secret SYSTEM "http://localhost:1/never-fetched">]>
                <project>
                  <name>&secret;</name>
                </project>
                """;

        assertThat(sections(new XmlChunker(), text)).containsExactly(
                new Section(4, 4, "project > name", "name", "element"));
    }
}
