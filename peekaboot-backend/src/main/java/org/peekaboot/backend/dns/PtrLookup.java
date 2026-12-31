package org.peekaboot.backend.dns;

import java.net.InetAddress;
import java.util.List;
import javax.naming.NamingException;

/** One reverse DNS query: every PTR name of an address, as DNS spells them. */
@FunctionalInterface
public interface PtrLookup {

    /**
     * An empty list where DNS knows the address but no name for it.
     *
     * @throws javax.naming.NameNotFoundException where DNS answers that the name does not exist, a final answer
     * @throws javax.naming.NoInitialContextException where the runtime has no DNS provider, final too
     * @throws NamingException on any other failure, which a later try may not repeat
     */
    List<String> names(InetAddress address) throws NamingException;
}
