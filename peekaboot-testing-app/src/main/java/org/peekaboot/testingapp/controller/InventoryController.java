package org.peekaboot.testingapp.controller;

import org.peekaboot.testingapp.inventory.InventoryRepository;
import org.peekaboot.testingapp.showcase.OriginRedirects;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PostMapping;

@Controller
public class InventoryController {

    private final InventoryRepository inventoryRepository;

    private final OriginRedirects originRedirects;

    public InventoryController(InventoryRepository inventoryRepository, OriginRedirects originRedirects) {

        this.inventoryRepository = inventoryRepository;
        this.originRedirects = originRedirects;
    }

    /** Puts every SKU back to its seeded quantity, so a demo that drained the stock can go on. */
    @PostMapping("/inventory/restock")
    public String restock() {

        inventoryRepository.restockAll();
        return originRedirects.redirectTo("/orders");
    }
}
