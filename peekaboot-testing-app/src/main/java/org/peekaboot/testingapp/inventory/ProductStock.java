package org.peekaboot.testingapp.inventory;

/** A product and how many of it are on the shelf. */
public record ProductStock(String sku, String name, int quantity) {}
