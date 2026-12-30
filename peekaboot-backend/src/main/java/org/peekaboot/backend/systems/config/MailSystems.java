package org.peekaboot.backend.systems.config;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.peekaboot.backend.domain.health.HealthConnection;
import org.peekaboot.backend.domain.health.MailConnection;
import org.peekaboot.backend.health.HealthConnectionSource;
import org.peekaboot.backend.systems.DeclaredSystem;
import org.peekaboot.backend.systems.DeclaredSystemsReader;
import org.peekaboot.backend.systems.HostPorts;
import org.peekaboot.backend.systems.SystemDetails;
import org.peekaboot.backend.systems.SystemKey;

/** The mail servers the mail health connections describe, one mail system each. */
public final class MailSystems implements DeclaredSystemsReader {

    private static final String COMPONENT = "mail";

    private final Supplier<List<HealthConnectionSource>> sources;

    public MailSystems(Supplier<List<HealthConnectionSource>> sources) {
        this.sources = sources;
    }

    @Override
    public List<DeclaredSystem> read() {
        return sources.get().stream()
                .filter(source -> COMPONENT.equals(source.component()))
                .flatMap(source -> source.connections().entrySet().stream())
                .filter(entry -> entry.getValue() instanceof MailConnection)
                .map(MailSystems::declared)
                .toList();
    }

    private static DeclaredSystem declared(Map.Entry<String, HealthConnection> entry) {
        MailConnection mail = (MailConnection) entry.getValue();
        String hostPort = HostPorts.format(mail.host(), mail.port());
        SystemDetails details =
                SystemDetails.empty().withHosts(List.of(hostPort)).withBean(entry.getKey());
        return new DeclaredSystem(SystemKey.mail(hostPort), details);
    }
}
