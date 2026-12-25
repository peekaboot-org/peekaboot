package org.peekaboot.testingapp.returns;

/** A stored return waiting for its refund; also the message on the returns topic. */
public record ReturnRequested(long returnId, String orderReference) {}
