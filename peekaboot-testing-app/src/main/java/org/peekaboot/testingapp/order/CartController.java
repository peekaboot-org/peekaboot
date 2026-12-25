package org.peekaboot.testingapp.order;

import java.math.BigDecimal;
import java.util.List;
import org.peekaboot.testingapp.shipping.ShippingRates;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class CartController {

    private final CheckoutService checkoutService;

    private final ShippingRates shippingRates;

    public CartController(CheckoutService checkoutService, ShippingRates shippingRates) {

        this.checkoutService = checkoutService;
        this.shippingRates = shippingRates;
    }

    @GetMapping("/cart")
    public String cart(Model model) {

        List<PricedItem> items = checkoutService.cart(CheckoutService.CUSTOMER_ID);
        BigDecimal shipping = shippingRates.rateFor(
                items.stream().mapToInt(PricedItem::quantity).sum());
        model.addAttribute("items", items);
        model.addAttribute("shipping", shipping);
        model.addAttribute("total", CheckoutService.total(items).add(shipping));
        return "cart";
    }
}
