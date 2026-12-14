package ch.admin.bit.jeap.context.domain.ingest;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class FileClassifierTest {

    @ParameterizedTest
    @CsvSource({
            "src/main/java/A.java,              java,       java,       SOURCE",
            "ui/src/App.tsx,                    tsx,        tsx,        SOURCE",
            "ui/src/app.ts,                     typescript, ts,         SOURCE",
            "ui/src/legacy.js,                  javascript, js,         SOURCE",
            "ui/src/index.html,                 html,       html,       SOURCE",
            "ui/src/style.css,                  css,        css,        SOURCE",
            "pom.xml,                           xml,        xml,        CONFIG",
            "README.md,                         markdown,   md,         DOCUMENTATION",
            "docs/architecture.adoc,            asciidoc,   adoc,       DOCUMENTATION",
            "src/main/resources/application.yml, yaml,      yml,        CONFIG",
            "package.json,                      json,       json,       CONFIG",
            "Dockerfile,                        dockerfile, dockerfile, CONFIG",
            "docker/Dockerfile.native,          dockerfile, dockerfile, CONFIG",
            "infra/main.tf,                     hcl,        tf,         CONFIG",
            "scripts/run.sh,                    shell,      sh,         SOURCE",
            "docs/diagrams/context.drawio,      text,       drawio,     DOCUMENTATION",
            "notes.unknownext,                  text,       unknownext, SOURCE",
            "LICENSE,                           text,       none,       SOURCE"})
    void classifiesByPath(String path, String language, String fileType, ContentKind contentKind) {
        assertThat(FileClassifier.classify(path))
                .isEqualTo(new FileClassifier.FileClass(language, fileType, contentKind));
    }

    @ParameterizedTest
    @CsvSource({
            // below a test directory: code, resources and documentation alike
            "src/test/java/ch/example/OrderServiceTest.java,                         java,       TEST",
            "inbox/src/test/java/ch/example/SequentialInboxIT.java,                  java,       TEST",
            "src/test/resources/application-test.yml,                                yaml,       TEST",
            "src/test/resources/fixtures/README.md,                                  markdown,   TEST",
            "test/order.js,                                                          javascript, TEST",
            "tests/test_orders.py,                                                   python,     TEST",
            "ui/src/app/__tests__/OrderList.tsx,                                     tsx,        TEST",
            "ui/e2e/src/app.e2e-spec.ts,                                             typescript, TEST",
            "Src/Test/Java/Upper.java,                                               java,       TEST",
            // test files of JavaScript and TypeScript by name, wherever they are
            "ui/src/app/order.service.spec.ts,                                       typescript, TEST",
            "ui/src/app/OrderList.test.tsx,                                          tsx,        TEST",
            "web/order.test.js,                                                      javascript, TEST",
            "web/OrderList.spec.jsx,                                                 javascript, TEST",
            // test-support libraries: their main code is what developers use in their tests
            "jeap-messaging-infrastructure-kafka-test/src/main/java/ch/admin/bit/jeap/messaging/kafka/test/TestKafkaListener.java, java, SOURCE",
            "jeap-messaging-it/src/main/java/ch/admin/bit/jeap/messaging/it/MessagingTestSupport.java, java, SOURCE",
            "lib/src/main/resources/test/defaults.yml,                               yaml,       CONFIG",
            // names that only look like tests
            "src/main/java/ch/example/TestDataFactory.java,                          java,       SOURCE",
            "src/main/java/ch/example/attestation/Attestation.java,                  java,       SOURCE",
            "docs/testing.md,                                                        markdown,   DOCUMENTATION",
            "test.json,                                                              json,       CONFIG",
            "ui/src/spec.ts,                                                         typescript, SOURCE",
            "api/order.spec.yaml,                                                    yaml,       CONFIG",
            "contest/Entry.java,                                                     java,       SOURCE"})
    void classifiesTestCode_byItsPath(String path, String language, ContentKind contentKind) {
        FileClassifier.FileClass fileClass = FileClassifier.classify(path);

        assertThat(fileClass.contentKind()).isEqualTo(contentKind);
        assertThat(fileClass.language()).isEqualTo(language);
    }
}
