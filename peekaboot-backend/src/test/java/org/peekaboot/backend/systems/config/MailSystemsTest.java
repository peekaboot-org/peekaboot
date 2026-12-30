package org.peekaboot.backend.systems.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.domain.health.HealthConnection;
import org.peekaboot.backend.domain.health.MailConnection;
import org.peekaboot.backend.health.HealthConnectionSource;
import org.peekaboot.backend.systems.SystemKey;

class MailSystemsTest {

    private final Map<String, HealthConnection> connections = new LinkedHashMap<>();

    private final HealthConnectionSource mailSource = new HealthConnectionSource() {
        @Override
        public String component() {
            return "mail";
        }

        @Override
        public Map<String, HealthConnection> connections() {
            return connections;
        }
    };

    private final MailSystems systems = new MailSystems(() -> List.of(mailSource));

    @Test
    void aMailSenderIsADeclaredMailSystem() {
        connections.put("mailSender", new MailConnection("smtp.example", 587));

        assertThat(systems.read()).singleElement().satisfies(declared -> {
            assertThat(declared.key()).isEqualTo(SystemKey.mail("smtp.example:587"));
            assertThat(declared.details().hosts()).containsExactly("smtp.example:587");
            assertThat(declared.details().bean()).isEqualTo("mailSender");
        });
    }

    @Test
    void aSenderWithoutAPortIsKeyedByItsHost() {
        connections.put("mailSender", new MailConnection("smtp.example", null));

        assertThat(systems.read()).singleElement().satisfies(declared -> {
            assertThat(declared.key()).isEqualTo(SystemKey.mail("smtp.example"));
            assertThat(declared.details().hosts()).containsExactly("smtp.example");
        });
    }
}
