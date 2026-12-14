package ch.admin.bit.jeap.context.testsupport;

import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The fixture repositories of the integration tests: a small mixed-language application, a documentation repository,
 * a repository the lifecycle tests change, code for navigation, a repository for the quality of search, two
 * repositories for its precision, and a class with its tests. Created once per JVM, since the Spring context - which is configured with their
 * URIs - is shared by all integration tests.
 */
public final class Fixtures {

    public static final String APP = "fixture-app";
    public static final String DOCS = "fixture-docs";
    public static final String LIFECYCLE = "fixture-lifecycle";
    public static final String CODE = "fixture-code";
    public static final String SEARCH = "fixture-search";
    public static final String PARCELS = "fixture-parcels";
    public static final String CATALOG = "fixture-catalog";
    public static final String TESTS = "fixture-tests";
    public static final String TYPOS = "fixture-typos";

    /** The main class of the tests repository, and its test. */
    public static final String INBOX = "src/main/java/ch/example/inbox/SequentialInbox.java";
    public static final String INBOX_TEST = "src/test/java/ch/example/inbox/SequentialInboxTest.java";
    /** A test of the frontend, a test by its name. */
    public static final String INBOX_SPEC = "web/src/inbox.spec.ts";
    /** The main code of a test-support library: what developers use in their tests, not a test. */
    public static final String INBOX_TEST_SUPPORT =
            "inbox-test/src/main/java/ch/example/inbox/test/InboxTestSupport.java";

    /** The module directory of the parcels repository: its name is in every path, as jeap is in jEAP's. */
    public static final String PARCELS_MODULE = "acme-shipping/";
    /** How many handlers in the parcels repository throw an IllegalStateException: more than a mention may have. */
    public static final int HANDLERS = 101;
    /** A section that two repositories contain word for word. */
    public static final String SUPPORT = """
            # Support

            Questions about the shipment platform go to the platform team. Outside office hours, the pager rotation
            answers.
            """;

    public static final FixtureRepository APP_REPOSITORY = app();
    public static final FixtureRepository DOCS_REPOSITORY = docs();
    public static final FixtureRepository LIFECYCLE_REPOSITORY = lifecycle();
    public static final FixtureRepository CODE_REPOSITORY = code();
    public static final FixtureRepository SEARCH_REPOSITORY = search();
    public static final FixtureRepository PARCELS_REPOSITORY = parcels();
    public static final FixtureRepository CATALOG_REPOSITORY = catalog();
    public static final FixtureRepository TESTS_REPOSITORY = tests();
    public static final FixtureRepository TYPOS_REPOSITORY = typos();

    /** The file of {@link #TYPOS} with a misspelled word that no other fixture contains. */
    public static final String TYPO_FILE = "docs/replay.md";
    /** The files of {@link #TYPOS} with the word as it is meant - far more than the one with the typo. */
    public static final int SEQUENTIAL_FILES = 24;

    private Fixtures() {
    }

    /**
     * A word misspelled once, in one file ({@code sequentail}), and spelled correctly in many others: the typo is
     * indexed, so it is not a word that no chunk contains.
     */
    private static FixtureRepository typos() {
        FixtureRepository repository = FixtureRepository.create(TYPOS);
        repository.write(TYPO_FILE, """
                # Replay

                A replay keeps the sequentail order of the stream it replays.
                """);
        for (int i = 0; i < SEQUENTIAL_FILES; i++) {
            repository.write("docs/streams/stream-%02d.md".formatted(i), """
                    # Stream %1$02d

                    The events of stream %1$02d are delivered in sequential order.
                    """.formatted(i));
        }
        // other notes, so that sequential stays a rare word of the index even if nothing else is indexed: a common one
        // is left out of the keyword search
        for (int i = 0; i < 200; i++) {
            repository.write("docs/notes/note-%03d.md".formatted(i), """
                    # Note %1$03d

                    A note about topic %1$03d.
                    """.formatted(i));
        }
        repository.commit("typos");
        return repository;
    }

    private static FixtureRepository app() {
        FixtureRepository repository = FixtureRepository.create(APP);
        repository
                .write("src/main/java/ch/example/orders/OrderController.java", """
                        package ch.example.orders;

                        import org.springframework.web.bind.annotation.GetMapping;
                        import org.springframework.web.bind.annotation.PathVariable;
                        import org.springframework.web.bind.annotation.RestController;

                        /**
                         * The REST endpoint of the orders.
                         */
                        @RestController
                        class OrderController {

                            private final OrderRepository orderRepository;

                            OrderController(OrderRepository orderRepository) {
                                this.orderRepository = orderRepository;
                            }

                            @GetMapping("/api/orders/{orderId}")
                            OrderDto findOrderById(@PathVariable String orderId) {
                                return OrderDto.from(orderRepository.findById(orderId));
                            }
                        }
                        """)
                .write("src/main/resources/application.yml", """
                        spring:
                          datasource:
                            url: jdbc:postgresql://orders-db:5432/orders
                            username: orders
                        """)
                .write("frontend/src/OrderList.tsx", """
                        import './order-list.css';

                        export function OrderList({ orders }: { orders: Order[] }) {
                          return <ul className="order-list">{orders.map(o => <li key={o.id}>{o.id}</li>)}</ul>;
                        }
                        """)
                .write("frontend/src/order-list.css", """
                        .order-list {
                          color: darkslategray;
                          list-style: square;
                        }
                        """)
                .write("Dockerfile", """
                        FROM eclipse-temurin:25-jre
                        COPY target/orders.jar /app/orders.jar
                        ENTRYPOINT ["java", "-jar", "/app/orders.jar"]
                        """)
                .write("infra/main.tf", """
                        resource "aws_ecs_service" "orders" {
                          name          = "orders-service"
                          desired_count = 2
                        }
                        """)
                .write("docs/deployment.md", """
                        # Deployment

                        ## Rolling out to ECS

                        The orders service is deployed as an ECS service with two tasks.
                        """)
                .write("pom.xml", """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <project>
                          <artifactId>orders-service</artifactId>
                          <dependencies>
                            <dependency>
                              <artifactId>spring-boot-starter-webmvc</artifactId>
                            </dependency>
                          </dependencies>
                        </project>
                        """)
                .write("frontend/package.json", """
                        {
                          "name": "orders-ui",
                          "scripts": {
                            "build": "ng build --configuration production"
                          }
                        }
                        """)
                .write("frontend/src/index.html", "<html><body><h1>Orders</h1><app-root></app-root></body></html>\n")
                .write("src/main/java/ch/example/orders/Broken.java", "class Broken { void unfinished( {\n")
                .write("notes.unknownext", "Plain text in a file type nobody knows: quarterly reconciliation\n")
                .write("package-lock.json", "{ \"lockfileVersion\": 3 }\n")
                .write("generated/Generated.java", "class Generated { }\n")
                .write("assets/logo.png", new byte[]{(byte) 0x89, 'P', 'N', 'G', 0, 0, 0, 13})
                .write("data/blob.dat", new byte[]{'a', 0, 'b', 0, 'c'})
                .write("data/latin1.txt", "Grüezi".getBytes(StandardCharsets.ISO_8859_1))
                .write("data/huge.txt", "x".repeat(100 * 1024))
                .write("src/main/resources/long-lines.txt", "y".repeat(1000) + "\n");
        repository.commit("orders application");
        return repository;
    }

    private static FixtureRepository docs() {
        FixtureRepository repository = FixtureRepository.create(DOCS);
        repository
                .write("README.md", """
                        # Orders handbook

                        How orders are reconciled with the ledger at the end of a quarter.
                        """);
        repository.commit("handbook");
        return repository;
    }

    private static FixtureRepository lifecycle() {
        FixtureRepository repository = FixtureRepository.create(LIFECYCLE);
        repository
                .write("src/Kept.java", "class Kept { String marker = \"keptMarker\"; }\n")
                .write("src/Modified.java", "class Modified { String marker = \"originalMarker\"; }\n")
                .write("src/Renamed.java", "class Renamed { String marker = \"renamedMarker\"; }\n")
                .write("src/Deleted.java", "class Deleted { String marker = \"deletedMarker\"; }\n");
        repository.commit("initial");
        return repository;
    }

    /** Code with known definitions, references and calls, for navigation. */
    private static FixtureRepository code() {
        FixtureRepository repository = FixtureRepository.create(CODE);
        repository
                .write("src/main/java/ch/example/billing/InvoiceRepository.java", """
                        package ch.example.billing;

                        public interface InvoiceRepository {
                            Invoice findById(String invoiceId);
                        }
                        """)
                .write("src/main/java/ch/example/billing/Invoice.java", """
                        package ch.example.billing;

                        public record Invoice(String id, long amount) {
                            static Invoice empty(String id) {
                                return new Invoice(id, 0);
                            }
                        }
                        """)
                .write("src/main/java/ch/example/billing/InvoiceService.java", """
                        package ch.example.billing;

                        public class InvoiceService {

                            private final InvoiceRepository repository;

                            public InvoiceService(InvoiceRepository repository) {
                                this.repository = repository;
                            }

                            /** Loads an invoice, or an empty one. */
                            public Invoice load(String invoiceId) {
                                Invoice invoice = repository.findById(invoiceId);
                                return invoice != null ? invoice : Invoice.empty(invoiceId);
                            }

                            public long total(String invoiceId) {
                                return load(invoiceId).amount();
                            }
                        }
                        """)
                .write("src/main/java/ch/example/billing/InvoiceController.java", """
                        package ch.example.billing;

                        public class InvoiceController {

                            private final InvoiceService invoiceService;

                            InvoiceController(InvoiceService invoiceService) {
                                this.invoiceService = invoiceService;
                            }

                            long total(String invoiceId) {
                                return invoiceService.total(invoiceId);
                            }
                        }
                        """)
                .write("web/src/invoice.ts", """
                        export function formatAmount(amount: number): string {
                          return (amount / 100).toFixed(2);
                        }
                        """)
                .write("web/src/InvoiceView.tsx", """
                        import { formatAmount } from './invoice';

                        export function InvoiceView({ amount }: { amount: number }) {
                          return <span>{formatAmount(amount)}</span>;
                        }
                        """);
        repository.commit("billing");
        return repository;
    }

    /**
     * What made search answer badly on real jEAP repositories: a product name in every path and all over a
     * stylesheet, names written in several spellings, configuration keys, file names and paths.
     */
    private static FixtureRepository search() {
        FixtureRepository repository = FixtureRepository.create(SEARCH);
        repository
                .write("web/src/styles/jeap.css", ":root {\n"
                        + IntStream.range(0, 40)
                        .mapToObj(i -> "  --jeap-color-%d: #%06x; /* jeap jeap */\n".formatted(i, i * 4097))
                        .collect(Collectors.joining())
                        + "}\n")
                .write("web/src/assets/jeap-logo.svg", "<svg><title>jEAP outbox</title></svg>\n")
                .write("src/main/java/ch/admin/bit/jeap/crypto/KeyReferenceCryptoService.java", """
                        package ch.admin.bit.jeap.crypto;

                        /**
                         * Encrypts and decrypts with a key referenced by its id.
                         */
                        public class KeyReferenceCryptoService {

                            public byte[] encrypt(byte[] plaintext, String keyReference) {
                                return plaintext;
                            }

                            public byte[] decrypt(byte[] ciphertext) {
                                return ciphertext;
                            }
                        }
                        """)
                .write("src/main/java/ch/admin/bit/jeap/outbox/OutboxRelay.java", """
                        package ch.admin.bit.jeap.outbox;

                        /** Sends the messages written to the outbox table. */
                        class OutboxRelay {
                            void relay() {
                            }
                        }
                        """)
                .write("docs/crypto.md", """
                        # Crypto

                        The KeyReferenceCryptoService encrypts with a key reference. Inject the KeyReferenceCryptoService
                        and call encrypt; the KeyReferenceCryptoService decrypts what it encrypted. A key reference crypto
                        service is configured per key.
                        """)
                .write("docs/outbox.md", """
                        # Transactional outbox

                        ## Configure the outbox

                        To configure the transactional outbox in jEAP, add the jEAP outbox dependency and configure
                        how often the outbox is relayed. jEAP then sends every message written in the transaction.
                        """)
                .write("docs/jeap-spring-boot-tx.md", """
                        # Transactions

                        ## Retrying after a database failover

                        A read is repeated once after a failover when jeap.datasource.aws.failover-retry.enabled is
                        set. The read replica is used for read-only transactions.
                        """)
                .write("Dockerfile", """
                        FROM eclipse-temurin:25-jre
                        ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
                        COPY target/app.jar /app/app.jar
                        """)
                .write("docs/java.md", """
                        # Java

                        The java tool reads its options from the command line. Options of the java tool: see the
                        tool documentation. Java options, tool options, java tool.
                        """)
                .write("service/README.md", """
                        # Service

                        Start it locally with SPRING_PROFILES_ACTIVE=local and an empty database on port 5432.
                        """)
                .write("docs/profiles.md", """
                        # Spring profiles

                        Spring profiles, active Spring profiles: the profiles active in Spring.
                        """)
                .write("docs/environments.md", """
                        # Active profiles

                        Spring activates profiles; active profiles are Spring profiles that are active.
                        """)
                .write("docs/activation.md", """
                        # Spring

                        Active Spring profiles. Spring profiles active. Profiles of Spring, active.
                        """)
                .write("config/spring.md", """
                        # Profiles

                        Spring: profiles active, active profiles, Spring profiles.
                        """)
                .write("service/src/main/resources/application.yml", """
                        server:
                          port: 8080
                        """)
                .write("config/application.yml", """
                        server:
                          port: 9090
                        """)
                .write("config/my_dir/settings.yml", "underscore: literal\n")
                .write("config/myXdir/settings.yml", "underscore: wildcard\n");
        repository.commit("search quality");
        return repository;
    }

    /**
     * What made search answer imprecisely on real jEAP repositories: its own name in a question, a configuration key
     * whose segment starts the name of a whole package of classes, a word in nearly every chunk, one file matching
     * a word many times, a placeholder value in an error message, an identifier in very many chunks.
     */
    private static FixtureRepository parcels() {
        String java = PARCELS_MODULE + "src/main/java/ch/acme/shipping/";
        FixtureRepository repository = FixtureRepository.create(PARCELS);
        repository
                .write(java + "labelarchive/LabelArchive.java", """
                        package ch.acme.shipping.labelarchive;

                        /**
                         * Compresses the labels with gzip before it archives them in the label store.
                         */
                        public class LabelArchive {

                            public byte[] compress(byte[] label) {
                                return label;
                            }
                        }
                        """)
                .write(PARCELS_MODULE + "docs/retention.md", """
                        # Retention

                        Acme deletes archived labels after parcels.label-archive.retention-days days, 90 by default.
                        Set parcels.label-archive.retention-days to 0 to keep them forever.
                        """)
                .write(PARCELS_MODULE + "docs/brand.md", "# Acme\n\n" + "Acme, ACME, acme and Acme again. ".repeat(12)
                        + "\n")
                .write(PARCELS_MODULE + "docs/printing.md", """
                        # Thermal printing

                        Acme prints the shipping label with a thermal printer on adhesive paper.
                        """)
                .write(PARCELS_MODULE + "docs/barcodes.md", """
                        # Barcodes

                        Acme labels carry a barcode in Code 128; the barcode symbology is fixed.
                        """)
                .write(java + "print/LabelPrinter.java", labelPrinter())
                .write(java + "print/PrinterRegistry.java", """
                        package ch.acme.shipping.print;

                        class PrinterRegistry {
                            LabelPrinter printer(String id) {
                                throw new IllegalArgumentException("There is no label printer with id '" + id
                                        + "' configured.");
                            }
                        }
                        """)
                .write(java + "print/ZebraPrinter.java", """
                        package ch.acme.shipping.print;

                        /** Prints on a printer made by Zebra. */
                        class ZebraPrinter {
                            void print(byte[] label) {
                            }
                        }
                        """)
                .write(PARCELS_MODULE + "docs/support.md", SUPPORT)
                .write(PARCELS_MODULE + "src/main/resources/process/templates/labelProcess.json", """
                        {
                          "name": "labelProcess",
                          "tasks": [ { "name": "printLabel" } ]
                        }
                        """);
        for (String suffix : new String[]{"Cleanup", "Metrics", "Controller", "Scheduler"}) {
            repository.write(java + "labelarchive/LabelArchive" + suffix + ".java", """
                    package ch.acme.shipping.labelarchive;

                    class LabelArchive%s {
                    }
                    """.formatted(suffix));
        }
        for (int i = 0; i < HANDLERS; i++) {
            repository.write(java + "handlers/Handler%03d.java".formatted(i), """
                    package ch.acme.shipping.handlers;

                    class Handler%03d {
                        void handle() {
                            throw new IllegalStateException("not ready");
                        }
                    }
                    """.formatted(i));
        }
        repository.commit("parcels");
        return repository;
    }

    /** Several methods mentioning the barcode, each long enough to be a chunk of its own. */
    private static String labelPrinter() {
        StringBuilder methods = new StringBuilder();
        for (String name : new String[]{"printBarcode", "scaleBarcode", "rotateBarcode", "checkBarcode",
                "encodeBarcode"}) {
            methods.append("""

                        /** The barcode of the label: %1$s draws the barcode, the barcode only, in barcode font. */
                        void %1$s(byte[] barcode) {
                            String barcodeText = new String(barcode);
                            System.out.println("barcode " + barcodeText + " of the label, barcode printed by %1$s");
                        }
                    """.formatted(name));
        }
        return "package ch.acme.shipping.print;\n\nclass LabelPrinter {\n" + methods + "}\n";
    }

    /** A catalogue of the repositories, and boilerplate that names them all. */
    private static FixtureRepository catalog() {
        FixtureRepository repository = FixtureRepository.create(CATALOG);
        repository
                .write("README.md", """
                        # Catalogue

                        - fixture-parcels: how it compresses the labels it archives, and how it prints them
                        - fixture-search: how search finds names
                        """)
                .write("docs/support.md", SUPPORT)
                .write("CHANGELOG.md", """
                        # Changelog

                        ## 1.0.0
                        - fixture-parcels compresses the labels it archives
                        """)
                .write("publiccode.yml", """
                        name: fixture-catalog
                        description: fixture-parcels compresses the labels it archives
                        """);
        repository.commit("catalogue");
        return repository;
    }

    /**
     * A class, its test, a test of the frontend, test data, a test-support library and the documentation - all about
     * the same thing, so that a question finds the test unless test code is left out.
     */
    private static FixtureRepository tests() {
        FixtureRepository repository = FixtureRepository.create(TESTS);
        repository
                .write(INBOX, """
                        package ch.example.inbox;

                        import java.util.ArrayList;
                        import java.util.HashMap;
                        import java.util.List;
                        import java.util.Map;

                        /**
                         * Handles events in their order: the sequential inbox buffers an event until its predecessor
                         * arrived, then handles both.
                         */
                        public class SequentialInbox {

                            private final List<String> handled = new ArrayList<>();
                            private final Map<String, InboxEvent> waiting = new HashMap<>();

                            public void receive(InboxEvent event) {
                                if (event.predecessor() != null && !handled.contains(event.predecessor())) {
                                    waiting.put(event.predecessor(), event);
                                    return;
                                }
                                handled.add(event.id());
                                InboxEvent next = waiting.remove(event.id());
                                if (next != null) {
                                    receive(next);
                                }
                            }

                            public List<String> handled() {
                                return List.copyOf(handled);
                            }
                        }
                        """)
                .write("src/main/java/ch/example/inbox/InboxEvent.java", """
                        package ch.example.inbox;

                        /** An event of the sequential inbox, with the id of the event that must come before it. */
                        public record InboxEvent(String id, String predecessor) {
                        }
                        """)
                .write(INBOX_TEST, """
                        package ch.example.inbox;

                        import org.junit.jupiter.api.Test;

                        import static org.assertj.core.api.Assertions.assertThat;

                        class SequentialInboxTest {

                            @Test
                            void buffersAnEvent_untilItsPredecessorArrived() {
                                SequentialInbox inbox = new SequentialInbox();

                                inbox.receive(new InboxEvent("second", "first"));
                                assertThat(inbox.handled()).isEmpty();

                                inbox.receive(new InboxEvent("first", null));
                                assertThat(inbox.handled()).containsExactly("first", "second");
                            }
                        }
                        """)
                .write("src/test/resources/application-test.yml", """
                        sequential-inbox:
                          # in the tests, an event waits for its predecessor for a second only
                          predecessor-timeout: 1s
                        """)
                .write(INBOX_SPEC, """
                        import { SequentialInboxView } from './inbox';

                        describe('SequentialInboxView', () => {
                          it('shows the events the sequential inbox buffers until their predecessor arrived', () => {
                            expect(new SequentialInboxView().waiting()).toEqual([]);
                          });
                        });
                        """)
                .write(INBOX_TEST_SUPPORT, """
                        package ch.example.inbox.test;

                        import ch.example.inbox.InboxEvent;
                        import ch.example.inbox.SequentialInbox;

                        /** Delivers events to a sequential inbox, in the tests of the services using it. */
                        public final class InboxTestSupport {

                            public static void deliver(SequentialInbox inbox, InboxEvent... events) {
                                for (InboxEvent event : events) {
                                    inbox.receive(event);
                                }
                            }
                        }
                        """)
                .write("docs/sequential-inbox.md", """
                        # Sequential inbox

                        The sequential inbox handles events in their order: it buffers an event until its predecessor
                        arrived, then handles both.
                        """);
        repository.commit("sequential inbox with tests");
        return repository;
    }
}
