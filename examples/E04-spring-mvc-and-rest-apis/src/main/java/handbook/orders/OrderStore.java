package handbook.orders;

import java.util.*;
import org.springframework.stereotype.Service;

@Service
class OrderStore {
    record Order(long id, String reference, int quantity) {}
    record Page(List<Order> items, Long nextAfter) {}
    static class Duplicate extends RuntimeException {}
    static class Missing extends RuntimeException {}

    private final NavigableMap<Long, Order> orders = new TreeMap<>();
    private final Set<String> references = new HashSet<>();
    private long lastId;

    synchronized Order create(String reference, int quantity) {
        if (!references.add(reference)) throw new Duplicate();
        Order order = new Order(++lastId, reference, quantity);
        orders.put(order.id(), order);
        return order;
    }

    synchronized Order get(long id) {
        Order order = orders.get(id);
        if (order == null) throw new Missing();
        return order;
    }

    synchronized Page page(long after, int limit) {
        var iterator = orders.tailMap(after, false).values().iterator();
        var items = new ArrayList<Order>();
        while (items.size() < limit && iterator.hasNext()) {
            items.add(iterator.next());
        }
        Long next = iterator.hasNext() ? items.getLast().id() : null;
        return new Page(List.copyOf(items), next);
    }
}
