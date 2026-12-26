package org.peekaboot.testingapp.order;

import java.math.BigDecimal;
import java.util.List;
import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.entity.OrderLine;
import org.peekaboot.testingapp.inventory.InventoryRepository;
import org.peekaboot.testingapp.inventory.Product;
import org.peekaboot.testingapp.inventory.UnknownProductException;
import org.peekaboot.testingapp.payment.PaymentClient;
import org.peekaboot.testingapp.repository.CartLineRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Pays for a customer's cart. The payment call sits inside the transaction, so a failed payment rolls the order
 * back. The checkout scenario shows what that costs: both databases' connections stay taken until the payment
 * service answers, the inventory's too, although its work is committed by then.
 */
@Service
public class CheckoutService {

    /** The shop has no sign-in: the checkout is this customer's. */
    public static final long CUSTOMER_ID = 1;

    private final CartLineRepository cartLineRepository;
    private final InventoryRepository inventoryRepository;
    private final OrderWriter orderWriter;
    private final PaymentClient paymentClient;

    public CheckoutService(
            CartLineRepository cartLineRepository,
            InventoryRepository inventoryRepository,
            OrderWriter orderWriter,
            PaymentClient paymentClient) {

        this.cartLineRepository = cartLineRepository;
        this.inventoryRepository = inventoryRepository;
        this.orderWriter = orderWriter;
        this.paymentClient = paymentClient;
    }

    public static BigDecimal total(List<PricedItem> items) {

        return items.stream().map(PricedItem::total).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public List<PricedItem> cart(long customerId) {

        return cartLineRepository.findByCustomerIdOrderById(customerId).stream()
                .map(line -> new PricedItem(product(line.getSku()), line.getQuantity()))
                .toList();
    }

    /** Returns the paid order's reference; the cart stays as it is, so it can be bought again. */
    @Transactional
    public String checkout(long customerId) {

        List<PricedItem> items = cart(customerId);
        reserve(items);

        List<OrderLine> lines = items.stream().map(PricedItem::toOrderLine).toList();
        CustomerOrder order = orderWriter.write(customerId, lines);
        order.setPaymentReference(paymentClient.charge(order.getReference(), total(items)));
        order.setStatus("PAID");
        orderWriter.announce(order, lines);
        return order.getReference();
    }

    /**
     * All lines or none. Each reservation commits on its own, in the other database, so a failed one gives the
     * earlier ones back; a failed payment keeps the stock reserved, fine for a demo.
     */
    private void reserve(List<PricedItem> items) {

        int reserved = 0;
        try {
            for (PricedItem item : items) {
                inventoryRepository.reserveStock(item.product().sku(), item.quantity());
                reserved++;
            }
        } catch (RuntimeException e) {
            items.subList(0, reserved)
                    .forEach(item -> inventoryRepository.addStock(item.product().sku(), item.quantity()));
            throw e;
        }
    }

    private Product product(String sku) {

        return inventoryRepository.findProduct(sku).orElseThrow(() -> new UnknownProductException(sku));
    }
}
