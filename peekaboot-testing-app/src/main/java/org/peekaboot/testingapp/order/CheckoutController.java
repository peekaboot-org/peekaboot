package org.peekaboot.testingapp.order;

import java.util.List;
import org.peekaboot.testingapp.entity.CustomerOrder;
import org.peekaboot.testingapp.repository.OrderRepository;
import org.peekaboot.testingapp.showcase.OriginRedirects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.server.ResponseStatusException;

@Controller
public class CheckoutController {

    private final CheckoutService checkoutService;

    private final OrderLimit orderLimit;

    private final OrderRepository orderRepository;

    private final OriginRedirects originRedirects;

    public CheckoutController(
            CheckoutService checkoutService,
            OrderLimit orderLimit,
            OrderRepository orderRepository,
            OriginRedirects originRedirects) {

        this.checkoutService = checkoutService;
        this.orderLimit = orderLimit;
        this.orderRepository = orderRepository;
        this.originRedirects = originRedirects;
    }

    @GetMapping("/checkout")
    public String cart(Model model) {

        List<PricedItem> items = checkoutService.cart(CheckoutService.CUSTOMER_ID);
        model.addAttribute("items", items);
        model.addAttribute("total", CheckoutService.total(items));
        return "checkout";
    }

    @PostMapping("/checkout")
    public String pay() {

        orderLimit.checkRoomForAnotherOrder();
        return originRedirects.redirectTo("/checkout/" + checkoutService.checkout(CheckoutService.CUSTOMER_ID));
    }

    @GetMapping("/checkout/{reference}")
    public String confirmation(@PathVariable("reference") String reference, Model model) {

        CustomerOrder order = orderRepository
                .findByReference(reference)
                .filter(found -> "PAID".equals(found.getStatus()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "no paid order " + reference));
        model.addAttribute("order", order);
        return "checkout-done";
    }
}
