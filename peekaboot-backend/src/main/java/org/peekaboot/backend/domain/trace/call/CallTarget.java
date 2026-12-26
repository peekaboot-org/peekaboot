package org.peekaboot.backend.domain.trace.call;

/** What a span called. The span's {@code callType} says which of the shapes it is. */
public sealed interface CallTarget permits HttpTarget, SqlTarget, DataStoreTarget, MessagingTarget {}
