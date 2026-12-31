package org.peekaboot.backend.dns;

import java.util.List;

/** What {@link ReverseDns} knows about one address's names so far. {@code names} is empty unless {@code RESOLVED}. */
public record AddressNames(Status status, List<String> names) {

    public static final AddressNames PENDING = new AddressNames(Status.PENDING, List.of());

    public static final AddressNames OFF = new AddressNames(Status.OFF, List.of());

    public static final AddressNames OVERFLOW = new AddressNames(Status.OVERFLOW, List.of());

    private static final int MOST_NAMES_OF_AN_OWN_HOST = 10;

    public AddressNames {
        names = List.copyOf(names);
    }

    /** Shared-address rule 1: an address with more than ten names is a shared cloud address, shown raw. */
    public boolean shared() {
        return names.size() > MOST_NAMES_OF_AN_OWN_HOST;
    }

    public enum Status {
        /** The lookup is still running or waiting for its next try. */
        PENDING,
        /** The answer is in and kept for the run: the names, or none where every try failed or DNS knows none. */
        RESOLVED,
        /** {@code peekaboot.reverse-dns.enabled} is false. */
        OFF,
        /** The cache is full, so the address is never looked up. */
        OVERFLOW
    }
}
