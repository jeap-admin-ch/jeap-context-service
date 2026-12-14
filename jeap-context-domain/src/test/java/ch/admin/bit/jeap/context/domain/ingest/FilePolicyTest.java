package ch.admin.bit.jeap.context.domain.ingest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FilePolicyTest {

    /** The defaults, with the additions of a repository. */
    private final FilePolicy policy = new FilePolicy(1000,
            Stream.concat(FilePolicy.DEFAULT_INCLUDE_PATTERNS.stream(), Stream.of("**/*.css", "**/*.png")).toList(),
            Stream.concat(FilePolicy.DEFAULT_EXCLUDE_PATTERNS.stream(), Stream.of("legacy/**", "**/*.generated.ts"))
                    .toList());

    private final FilePolicy defaults = new FilePolicy(1000, FilePolicy.DEFAULT_INCLUDE_PATTERNS,
            FilePolicy.DEFAULT_EXCLUDE_PATTERNS);

    @ParameterizedTest
    @ValueSource(strings = {"node_modules/x/index.js", "web/node_modules/x.js", "target/classes/A.java",
            "package-lock.json", "ui/yarn.lock", ".terraform.lock.hcl", "src/__snapshots__/A.test.tsx.snap",
            "dist/app.min.js", "mvnw", "legacy/Old.java", "src/api/client.generated.ts", "generated.generated.ts",
            "ui/pnpm-lock.yaml", ".mvn/wrapper/maven-wrapper.properties", "app/build/generated/A.java",
            "THIRD-PARTY-LICENSES.md", "lib/THIRD-PARTY.md", "SECURITY.md", "CONTRIBUTING.md", "CODE_OF_CONDUCT.md",
            "LICENSE", "LICENSE.md", "NOTICE", "web/dist/main.js.map", ".git/config", "a/.git/HEAD"})
    void excludedPaths(String path) {
        assertThat(policy.beforeLoading(path, 10)).contains(SkipReason.EXCLUDED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"src/main/java/A.java", "README.md", "README", "docs/README.adoc", "Dockerfile",
            "docker/Dockerfile.jvm", "Jenkinsfile", "infra/main.tf", "build.gradle", "build.gradle.kts",
            "docs/target-architecture.md", "src/legacy/Current.java", "mvnw.md", "pom.xml", "module/pom.xml",
            "frontend/package.json", "src/main/resources/application.yml", "deploy/values.yaml",
            "src/main/resources/application.properties", "pyproject.toml", "src/main/avro/Event.avdl",
            "src/main/resources/META-INF/additional-spring-configuration-metadata.json",
            "src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports",
            "src/main/resources/META-INF/spring.factories", "schema/event.schema.json", "api/openapi.yaml",
            "api/openapi-v2.json", "db/migration/V1__init.sql", "scripts/run.sh", "web/src/app.ts", "web/App.tsx",
            "web/index.html", "lib/util.mjs", "tools/check.py", "cmd/main.go", "src/lib.rs", "Build.groovy",
            "src/main/kotlin/A.kt", "infra/vars.hcl", "docs/guide.adoc",
            "descriptor/jeap/event/reactionsobservedevent/ReactionsObservedEvent.json",
            "src/test/resources/registry/descriptor/jme/command/DoItCommand.json",
            "archive-types/jeap/processsnapshot/ProcessSnapshot.json",
            "jeap-message-type-registry/schema/descriptor.schema.json",
            "web/styles/site.css"})
    void includedPaths(String path) {
        assertThat(policy.beforeLoading(path, 10)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"web/styles/site.css", "assets/logo.svg", "notes.txt", "data/sample.csv",
            "src/test/resources/payload.json", "config/key.pem", ".env", "web/.env.local", ".npmrc", "id_rsa",
            "certs/server.crt", "settings.xml", "src/main/resources/logback-spring.xml", "index-types/x/X.json",
            "package.json.bak", "openapi.txt"})
    void notIncludedByDefault(String path) {
        assertThat(defaults.beforeLoading(path, 10)).contains(SkipReason.NOT_INCLUDED);
    }

    @Test
    void exclude_winsOverInclude() {
        FilePolicy narrow = new FilePolicy(1000, List.of("**/*.md"), List.of("docs/internal/**"));

        assertThat(narrow.beforeLoading("docs/guide.md", 10)).isEmpty();
        assertThat(narrow.beforeLoading("docs/internal/secret.md", 10)).contains(SkipReason.EXCLUDED);
        assertThat(narrow.beforeLoading("src/A.java", 10)).contains(SkipReason.NOT_INCLUDED);
    }

    @Test
    void binaryExtension_andSize_areCheckedBeforeLoading() {
        assertThat(policy.beforeLoading("img/logo.png", 10)).contains(SkipReason.BINARY);
        assertThat(policy.beforeLoading("data/big.json.schema.json", 1001)).contains(SkipReason.OVERSIZE);
        assertThat(policy.beforeLoading("data/ok.schema.json", 1000)).isEmpty();
        // a file nobody asked for is reported as such, whatever else it is
        assertThat(defaults.beforeLoading("img/logo.PNG", 10)).contains(SkipReason.NOT_INCLUDED);
    }

    @Test
    void globs_supportAlternatives() {
        assertThat(FilePolicy.glob("**/openapi*.{json,yaml,yml}").matcher("api/openapi-v1.yml").matches()).isTrue();
        assertThat(FilePolicy.glob("**/openapi*.{json,yaml,yml}").matcher("api/openapi.xml").matches()).isFalse();
        assertThat(FilePolicy.glob("{src,lib}/**/*.{java,{kt,kts}}").matcher("lib/a/B.kts").matches()).isTrue();
        assertThat(FilePolicy.glob("a,b.md").matcher("a,b.md").matches()).isTrue();
        assertThat(FilePolicy.glob("docs/?.md").matcher("docs/a.md").matches()).isTrue();
        assertThat(FilePolicy.glob("docs/?.md").matcher("docs/ab.md").matches()).isFalse();
        assertThat(FilePolicy.glob("*.md").matcher("docs/a.md").matches()).isFalse();
        assertThat(FilePolicy.glob("[a].md").matcher("[a].md").matches()).isTrue();
    }

    @Test
    void invalidGlobs_areRejected() {
        assertThatThrownBy(() -> FilePolicy.glob("**/*.{json,yml")).hasMessageContaining("does not close");
        assertThatThrownBy(() -> FilePolicy.glob("**/*.json}")).hasMessageContaining("did not open");
        assertThatThrownBy(() -> FilePolicy.glob(" ")).hasMessageContaining("blank");
    }

    @Test
    void theDefaultLists_arePrintedInTheDocumentation() throws IOException {
        // an instance that replaces a list copies it from there
        String documentation = Files.readString(Path.of("..", "docs", "configuration.md"));

        assertThat(Stream.concat(FilePolicy.DEFAULT_INCLUDE_PATTERNS.stream(),
                FilePolicy.DEFAULT_EXCLUDE_PATTERNS.stream()))
                .allSatisfy(pattern -> assertThat(documentation).contains("\"" + pattern + "\""));
        assertThat(documentation.split("\"\\*\\*/", -1)).hasSize(
                FilePolicy.DEFAULT_INCLUDE_PATTERNS.size() + FilePolicy.DEFAULT_EXCLUDE_PATTERNS.size() + 1);
    }

    @Test
    void content_isTextOnlyIfUtf8WithoutNulBytes() {
        assertThat(FilePolicy.decode("Grüezi\n".getBytes(StandardCharsets.UTF_8)).text()).isEqualTo("Grüezi\n");
        assertThat(FilePolicy.decode("﻿with bom".getBytes(StandardCharsets.UTF_8)).text()).isEqualTo("with bom");
        assertThat(FilePolicy.decode(new byte[]{'a', 0, 'b'}).skipReason()).isEqualTo(SkipReason.BINARY);
        assertThat(FilePolicy.decode("Grüezi".getBytes(StandardCharsets.ISO_8859_1)).skipReason())
                .isEqualTo(SkipReason.NOT_UTF8);
    }
}
