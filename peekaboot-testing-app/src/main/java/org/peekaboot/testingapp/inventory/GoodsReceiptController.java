package org.peekaboot.testingapp.inventory;

import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.peekaboot.testingapp.repository.GoodsReceiptRepository;
import org.peekaboot.testingapp.showcase.OriginRedirects;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
class GoodsReceiptController {

    private static final int MAX_QUANTITY = 1000;

    /** Few enough digits to parse whatever was sent. */
    private static final Pattern QUANTITY = Pattern.compile("\\d{1,4}");

    private final GoodsReceiptService goodsReceiptService;
    private final GoodsReceiptRepository goodsReceiptRepository;
    private final InventoryRepository inventoryRepository;
    private final OriginRedirects originRedirects;

    GoodsReceiptController(
            GoodsReceiptService goodsReceiptService,
            GoodsReceiptRepository goodsReceiptRepository,
            InventoryRepository inventoryRepository,
            OriginRedirects originRedirects) {

        this.goodsReceiptService = goodsReceiptService;
        this.goodsReceiptRepository = goodsReceiptRepository;
        this.inventoryRepository = inventoryRepository;
        this.originRedirects = originRedirects;
    }

    @GetMapping("/goods-receipts")
    String page(Model model) {

        return page(model, "", "", "", null);
    }

    @PostMapping("/goods-receipts")
    String receive(
            @RequestParam("sku") String sku,
            @RequestParam(name = "quantity", defaultValue = "") String quantity,
            @RequestParam(name = "deliveryNote", defaultValue = "") String deliveryNote,
            Model model) {

        int units = QUANTITY.matcher(quantity).matches() ? Integer.parseInt(quantity) : 0;
        if (units < 1 || units > MAX_QUANTITY) {
            return page(model, sku, quantity, deliveryNote, "Please enter a quantity from 1 to 1,000.");
        }
        Optional<Product> product = inventoryRepository.findProduct(sku);
        if (product.isEmpty()) {
            return page(model, sku, quantity, deliveryNote, "We have no product with the number " + sku + ".");
        }
        // MySQL ignores case, so what was typed may differ from the product's own number.
        goodsReceiptService.receive(product.get().sku(), units, deliveryNote);
        return originRedirects.redirectTo("/goods-receipts");
    }

    private String page(Model model, String sku, String quantity, String deliveryNote, @Nullable String error) {

        model.addAttribute("products", inventoryRepository.stockLevels());
        model.addAttribute("receipts", goodsReceiptRepository.findTop10ByOrderByIdDesc());
        model.addAttribute("sku", sku);
        model.addAttribute("quantity", quantity);
        model.addAttribute("deliveryNote", deliveryNote);
        model.addAttribute("maxQuantity", MAX_QUANTITY);
        model.addAttribute("error", error);
        return "goods-receipt";
    }
}
