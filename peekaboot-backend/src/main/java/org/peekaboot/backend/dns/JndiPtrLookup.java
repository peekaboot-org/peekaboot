package org.peekaboot.backend.dns;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import javax.naming.Context;
import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.DirContext;
import javax.naming.directory.InitialDirContext;

/**
 * Asks DNS through the JDK's JNDI provider ({@code jdk.naming.dns}), because {@link InetAddress}
 * returns one name where an address may have several. No provider URL is set, so the
 * platform's resolvers are asked.
 */
final class JndiPtrLookup implements PtrLookup {

    private static final String PTR = "PTR";
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    @Override
    @SuppressWarnings("BanJNDI") // the DNS provider alone: its PTR values are strings, and the name is built from an IP
    public List<String> names(InetAddress address) throws NamingException {
        DirContext context = new InitialDirContext(environment());
        try {
            Attribute ptr = context.getAttributes(reverseName(address), new String[] {PTR})
                    .get(PTR);
            if (ptr == null) {
                return List.of();
            }
            List<String> names = new ArrayList<>(ptr.size());
            for (int i = 0; i < ptr.size(); i++) {
                names.add(String.valueOf(ptr.get(i)));
            }
            return List.copyOf(names);
        } finally {
            context.close();
        }
    }

    private static Properties environment() {
        Properties environment = new Properties();
        environment.setProperty(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.dns.DnsContextFactory");
        // one round of 1 s, then one of 2 s per server; ReverseDns retries on top of that
        environment.setProperty("com.sun.jndi.dns.timeout.initial", "1000");
        environment.setProperty("com.sun.jndi.dns.timeout.retries", "1");
        return environment;
    }

    /** {@code 5.2.0.192.in-addr.arpa} for 192.0.2.5, the nibble form under {@code ip6.arpa} for IPv6. */
    static String reverseName(InetAddress address) {
        byte[] bytes = address.getAddress();
        StringBuilder name = new StringBuilder();
        for (int i = bytes.length - 1; i >= 0; i--) {
            int value = bytes[i] & 0xff;
            if (address instanceof Inet4Address) {
                name.append(value).append('.');
            } else {
                name.append(HEX[value & 0xf])
                        .append('.')
                        .append(HEX[value >>> 4])
                        .append('.');
            }
        }
        return name.append(address instanceof Inet4Address ? "in-addr.arpa" : "ip6.arpa")
                .toString();
    }
}
