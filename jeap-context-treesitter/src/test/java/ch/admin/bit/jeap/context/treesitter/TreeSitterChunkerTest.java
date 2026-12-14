package ch.admin.bit.jeap.context.treesitter;

import ch.admin.bit.jeap.context.domain.ingest.ContentChunker;
import ch.admin.bit.jeap.context.domain.ingest.ContentChunker.Section;
import ch.admin.bit.jeap.context.domain.ingest.FileClassifier;
import ch.admin.bit.jeap.context.domain.ingest.GenericTextChunker;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TreeSitterChunkerTest {

    private final IndexingTreeSitterConfiguration configuration = new IndexingTreeSitterConfiguration();

    private static List<Section> sections(ContentChunker chunker, String text) {
        return chunker.sections(text, GenericTextChunker.lines(text));
    }

    @Test
    void java_typeHeaderAndEveryMember_withThePathOfTheType() {
        String text = """
                package ch.example.orders;

                import java.util.List;

                /** The REST endpoint of the orders. */
                @RestController
                class OrderController {

                    private final OrderRepository orderRepository;

                    OrderController(OrderRepository orderRepository) {
                        this.orderRepository = orderRepository;
                    }

                    /** Finds an order. */
                    @GetMapping("/api/orders/{orderId}")
                    OrderDto findOrderById(@PathVariable String orderId) {
                        return OrderDto.from(orderRepository.findById(orderId));
                    }

                    record OrderDto(String id) {
                        static OrderDto from(Order order) {
                            return new OrderDto(order.id());
                        }
                    }
                }
                """;
        ContentChunker chunker = configuration.treeSitterJavaChunker();

        assertThat(chunker.supports(FileClassifier.classify("src/OrderController.java"))).isTrue();
        assertThat(sections(chunker, text)).containsExactly(
                new Section(6, 8, "OrderController", "OrderController", "class"),
                new Section(9, 9, "OrderController > orderRepository", "orderRepository", "field"),
                new Section(11, 13, "OrderController > OrderController", "OrderController", "constructor"),
                new Section(16, 19, "OrderController > findOrderById", "findOrderById", "method"),
                new Section(21, 21, "OrderController > OrderDto", "OrderDto", "record"),
                new Section(22, 24, "OrderController > OrderDto > from", "from", "method"));
    }

    @Test
    void typescript_exportedFunctionsInterfacesAndClasses() {
        String text = """
                import { Order } from './order';

                export interface OrderFilter {
                  status: string;
                }

                export function filterOrders(orders: Order[], filter: OrderFilter): Order[] {
                  return orders.filter(o => o.status === filter.status);
                }

                export class OrderService {
                  load(): Order[] {
                    return [];
                  }
                }
                """;

        assertThat(sections(configuration.treeSitterTypescriptChunker(), text)).containsExactly(
                new Section(3, 5, "OrderFilter", "OrderFilter", "interface"),
                new Section(7, 9, "filterOrders", "filterOrders", "function"),
                new Section(11, 11, "OrderService", "OrderService", "class"),
                new Section(12, 14, "OrderService > load", "load", "method"));
    }

    @Test
    void tsx_componentAsConstant() {
        String text = """
                export const OrderList = ({ orders }: Props) => (
                  <ul className="order-list">{orders.map(o => <li key={o.id}>{o.id}</li>)}</ul>
                );
                """;

        assertThat(sections(configuration.treeSitterTsxChunker(), text)).containsExactly(
                new Section(1, 3, "OrderList", "OrderList", "variable"));
    }

    @Test
    void javascript_functions() {
        String text = "function formatOrder(order) {\n  return order.id;\n}\n";

        assertThat(sections(configuration.treeSitterJavascriptChunker(), text)).containsExactly(
                new Section(1, 3, "formatOrder", "formatOrder", "function"));
    }

    @Test
    void syntaxErrors_fail_soThatTheFileIsChunkedGenerically() {
        assertThatThrownBy(() -> sections(configuration.treeSitterJavaChunker(), "class Broken { void x( { }"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
