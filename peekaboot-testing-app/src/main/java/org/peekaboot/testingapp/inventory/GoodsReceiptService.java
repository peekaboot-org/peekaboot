package org.peekaboot.testingapp.inventory;

import java.time.Instant;
import org.peekaboot.testingapp.entity.GoodsReceipt;
import org.peekaboot.testingapp.repository.GoodsReceiptRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Books a delivery in. It carries an intended mistake: the stock and the receipts live in two databases without a
 * common transaction, the stock goes first, and nothing checks the note's length. A note too long for its column
 * therefore fails the receipt after the stock was raised, and every further try raises it again.
 */
@Service
public class GoodsReceiptService {

    private static final Logger log = LoggerFactory.getLogger(GoodsReceiptService.class);

    private final InventoryRepository inventoryRepository;
    private final GoodsReceiptRepository goodsReceiptRepository;

    public GoodsReceiptService(InventoryRepository inventoryRepository, GoodsReceiptRepository goodsReceiptRepository) {

        this.inventoryRepository = inventoryRepository;
        this.goodsReceiptRepository = goodsReceiptRepository;
    }

    public void receive(String sku, int quantity, String deliveryNote) {

        inventoryRepository.addStock(sku, quantity);
        log.info("added {} x {} to stock", quantity, sku);

        GoodsReceipt receipt = new GoodsReceipt();
        receipt.setSku(sku);
        receipt.setQuantity(quantity);
        receipt.setDeliveryNote(deliveryNote);
        receipt.setReceivedAt(Instant.now());
        log.info("goods receipt {} booked", goodsReceiptRepository.save(receipt).getId());
    }
}
