package org.peekaboot.testingapp.controller;

import org.peekaboot.testingapp.inventory.InventoryRepository;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class InventoryApi {

    private final InventoryRepository inventoryRepository;

    public InventoryApi(InventoryRepository inventoryRepository) {

        this.inventoryRepository = inventoryRepository;
    }

    /** The restock without a redirect, so a script reads this request's own trace from the response. */
    @PostMapping("/api/inventory/restock")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void restock() {

        inventoryRepository.restockAll();
    }
}
