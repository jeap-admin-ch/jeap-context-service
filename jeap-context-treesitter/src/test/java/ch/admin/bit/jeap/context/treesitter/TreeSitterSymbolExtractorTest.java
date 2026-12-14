package ch.admin.bit.jeap.context.treesitter;

import ch.admin.bit.jeap.context.domain.ingest.SymbolExtractor;
import ch.admin.bit.jeap.context.domain.port.StoredReference;
import ch.admin.bit.jeap.context.domain.port.StoredSymbol;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class TreeSitterSymbolExtractorTest {

    private final IndexingTreeSitterConfiguration configuration = new IndexingTreeSitterConfiguration();

    @Test
    void java_definitionsWithQualifiedNames_andReferencesWithTheirCaller() {
        String text = """
                package ch.example.orders;

                import ch.example.orders.repository.OrderRepository;

                /** The REST endpoint of the orders. */
                @RestController
                public class OrderController extends BaseController implements OrderApi {

                    private final OrderRepository orderRepository;

                    /** Finds an order. */
                    @GetMapping("/api/orders/{orderId}")
                    public OrderDto findOrderById(String orderId) {
                        return OrderDto.from(orderRepository.findById(orderId));
                    }

                    List<OrderDto> all() {
                        return orderRepository.findAll().stream().map(OrderDto::from).toList();
                    }
                }
                """;

        SymbolExtractor.Extraction extraction = configuration.treeSitterJavaSymbols().extract("Orders.java", text);

        assertThat(extraction.symbols())
                .extracting(StoredSymbol::qualifiedName, StoredSymbol::kind, StoredSymbol::nameLine,
                        StoredSymbol::visibility)
                .containsExactly(
                        tuple("OrderController", "class", 7, "public"),
                        tuple("OrderController.orderRepository", "field", 9, "private"),
                        tuple("OrderController.findOrderById", "method", 13, "public"),
                        tuple("OrderController.all", "method", 17, "package"));
        StoredSymbol findOrderById = extraction.symbols().get(2);
        assertThat(findOrderById.startLine()).isEqualTo(12);
        assertThat(findOrderById.endLine()).isEqualTo(15);
        assertThat(findOrderById.signature())
                .isEqualTo("@GetMapping(\"/api/orders/{orderId}\") public OrderDto findOrderById(String orderId)");
        assertThat(findOrderById.docComment()).isEqualTo("Finds an order.");

        assertThat(extraction.references())
                .extracting(StoredReference::name, StoredReference::kind, StoredReference::line,
                        StoredReference::enclosing)
                .contains(
                        tuple("OrderRepository", "import", 3, null),
                        tuple("RestController", "type_reference", 6, "OrderController"),
                        tuple("BaseController", "inheritance", 7, "OrderController"),
                        tuple("OrderApi", "inheritance", 7, "OrderController"),
                        tuple("OrderRepository", "type_reference", 9, "OrderController.orderRepository"),
                        tuple("from", "call", 14, "OrderController.findOrderById"),
                        tuple("findById", "call", 14, "OrderController.findOrderById"),
                        tuple("findAll", "call", 18, "OrderController.all"),
                        tuple("from", "call", 18, "OrderController.all"))
                .doesNotContain(tuple("findOrderById", "call", 13, "OrderController.findOrderById"));
        StoredReference findById = extraction.references().stream()
                .filter(reference -> reference.name().equals("findById")).findFirst().orElseThrow();
        assertThat(text.lines().toList().get(13).substring(findById.column(), findById.endColumn()))
                .isEqualTo("findById");
    }

    @Test
    void tsx_functionsComponentsAndTheirUse() {
        String text = """
                import { formatOrder } from './format';

                export const OrderList = ({ orders }: Props) => (
                  <ul>{orders.map(o => <OrderRow key={o.id} order={o} />)}</ul>
                );

                export function OrderRow({ order }: { order: Order }) {
                  return <li>{formatOrder(order)}</li>;
                }
                """;

        SymbolExtractor.Extraction extraction = configuration.treeSitterTsxSymbols().extract("OrderList.tsx", text);

        assertThat(extraction.symbols()).extracting(StoredSymbol::qualifiedName, StoredSymbol::kind,
                StoredSymbol::visibility).containsExactly(
                tuple("OrderList", "function", "export"),
                tuple("OrderRow", "function", "export"));
        assertThat(extraction.references()).extracting(StoredReference::name, StoredReference::kind,
                StoredReference::enclosing).contains(
                tuple("formatOrder", "import", null),
                tuple("OrderRow", "instantiation", "OrderList"),
                tuple("formatOrder", "call", "OrderRow"),
                tuple("Props", "type_reference", "OrderList"),
                tuple("Order", "type_reference", "OrderRow"));
    }
}
