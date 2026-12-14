package org.peekaboot.testingapp.messaging;

/** The {@link OrderTopics#PARTNER_ORDERS} message, as the partner's system writes it. */
public record PartnerOrder(String sku, int quantity) {}
