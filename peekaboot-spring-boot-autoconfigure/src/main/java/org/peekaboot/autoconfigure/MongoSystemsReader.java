package org.peekaboot.autoconfigure;

import com.mongodb.ConnectionString;
import java.util.List;
import org.peekaboot.backend.analysis.SystemNames;
import org.peekaboot.backend.systems.DeclaredSystem;
import org.peekaboot.backend.systems.DeclaredSystemsReader;
import org.peekaboot.backend.systems.SystemDetails;
import org.peekaboot.backend.systems.SystemKey;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.mongodb.autoconfigure.MongoConnectionDetails;

/**
 * Declares one MongoDB store for each connection details bean, keyed by its first host. Reads the hosts and the
 * database from the connection string and nothing else, so its credentials never reach a system.
 */
final class MongoSystemsReader implements DeclaredSystemsReader {

    private final ObjectProvider<MongoConnectionDetails> connectionDetails;

    MongoSystemsReader(ObjectProvider<MongoConnectionDetails> connectionDetails) {
        this.connectionDetails = connectionDetails;
    }

    @Override
    public List<DeclaredSystem> read() {
        return connectionDetails
                .orderedStream()
                .map(MongoConnectionDetails::getConnectionString)
                .filter(connectionString -> !connectionString.getHosts().isEmpty())
                .map(MongoSystemsReader::declared)
                .toList();
    }

    private static DeclaredSystem declared(ConnectionString connectionString) {
        List<String> hosts = connectionString.getHosts();
        return new DeclaredSystem(
                SystemKey.store("mongodb", hosts.getFirst()),
                SystemDetails.empty()
                        .withProduct(SystemNames.displayName("mongodb"))
                        .withHosts(hosts)
                        .withDatabase(connectionString.getDatabase()));
    }
}
