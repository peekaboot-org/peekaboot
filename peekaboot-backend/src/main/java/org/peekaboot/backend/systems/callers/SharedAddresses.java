package org.peekaboot.backend.systems.callers;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.peekaboot.backend.dns.AddressNames;
import org.peekaboot.backend.dns.ReverseDns;

/**
 * Judges which callers to list and which addresses to show raw. A name that many callers share, or an address with
 * too many names, says nothing about who called.
 */
public final class SharedAddresses {

    /** At this many callers only the busiest are listed, and only they are resolved. */
    static final int MOST_LISTED = 10;

    /** A name this many listed addresses share names a service, not a caller. */
    static final int SHARING_ADDRESSES = 10;

    private static final Comparator<Map.Entry<CallerAddress, Long>> BUSIEST_FIRST =
            Map.Entry.<CallerAddress, Long>comparingByValue()
                    .reversed()
                    .thenComparing(entry -> entry.getKey().address())
                    .thenComparing(entry -> String.valueOf(entry.getKey().via()));

    private SharedAddresses() {}

    /** Only the listed addresses are looked up. Rule 2 counts every caller address whose names are already cached. */
    public static Callers judge(Map<CallerAddress, Long> window, ReverseDns dns) {
        long externalCalls = window.getOrDefault(CallerAddress.EXTERNAL, 0L);
        long untracked = window.getOrDefault(CallerAddress.UNTRACKED, 0L);
        List<Map.Entry<CallerAddress, Long>> callers = window.entrySet().stream()
                .filter(entry -> entry.getKey().address() != null)
                .sorted(BUSIEST_FIRST)
                .toList();
        List<Map.Entry<CallerAddress, Long>> listed = callers.subList(0, Math.min(callers.size(), MOST_LISTED));
        long moreCalls = untracked
                + callers.stream()
                        .skip(listed.size())
                        .mapToLong(Map.Entry::getValue)
                        .sum();

        Map<String, AddressNames> names = new HashMap<>();
        listed.forEach(entry -> names.computeIfAbsent(entry.getKey().address(), dns::namesOf));
        Map<String, List<String>> cachedNames = new HashMap<>();
        callers.forEach(entry -> cachedNames.computeIfAbsent(
                entry.getKey().address(),
                address -> names.containsKey(address)
                        ? names.get(address).names()
                        : dns.cachedNamesOf(address).map(AddressNames::names).orElse(List.of())));
        Set<String> sharedNames = namesOfTooManyAddresses(cachedNames.values());

        List<CallerRow> rows = new ArrayList<>();
        for (Map.Entry<CallerAddress, Long> entry : listed) {
            String address = entry.getKey().address();
            AddressNames known = names.get(address);
            boolean shared = known.shared() || known.names().stream().anyMatch(sharedNames::contains);
            rows.add(new CallerRow(
                    address,
                    entry.getKey().via(),
                    shared ? List.of() : known.names(),
                    shared,
                    known.status() == AddressNames.Status.PENDING,
                    entry.getValue()));
        }
        return new Callers(callers.size(), rows, externalCalls, callers.size() - listed.size(), moreCalls);
    }

    private static Set<String> namesOfTooManyAddresses(Collection<List<String>> namesPerAddress) {
        Map<String, Integer> addressesPerName = new HashMap<>();
        namesPerAddress.forEach(
                known -> new HashSet<>(known).forEach(name -> addressesPerName.merge(name, 1, Integer::sum)));
        Set<String> tooMany = new HashSet<>();
        addressesPerName.forEach((name, addresses) -> {
            if (addresses >= SHARING_ADDRESSES) {
                tooMany.add(name);
            }
        });
        return tooMany;
    }
}
