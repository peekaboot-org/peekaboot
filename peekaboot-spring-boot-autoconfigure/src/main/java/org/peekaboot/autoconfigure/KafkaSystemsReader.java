package org.peekaboot.autoconfigure;

import java.util.List;
import org.peekaboot.backend.analysis.SystemNames;
import org.peekaboot.backend.systems.DeclaredSystem;
import org.peekaboot.backend.systems.DeclaredSystemsReader;
import org.peekaboot.backend.systems.SystemDetails;
import org.peekaboot.backend.systems.SystemKey;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;

/** Declares one Kafka cluster for each connection details bean that names bootstrap servers. */
final class KafkaSystemsReader implements DeclaredSystemsReader {

    private final ObjectProvider<KafkaConnectionDetails> connectionDetails;

    KafkaSystemsReader(ObjectProvider<KafkaConnectionDetails> connectionDetails) {
        this.connectionDetails = connectionDetails;
    }

    @Override
    public List<DeclaredSystem> read() {
        return connectionDetails
                .orderedStream()
                .map(KafkaConnectionDetails::getBootstrapServers)
                .filter(servers -> !servers.isEmpty())
                .map(servers -> new DeclaredSystem(
                        SystemKey.kafkaBootstrap(servers.getFirst()),
                        SystemDetails.empty()
                                .withProduct(SystemNames.displayName("kafka"))
                                .withBootstrapServers(servers)))
                .toList();
    }
}
