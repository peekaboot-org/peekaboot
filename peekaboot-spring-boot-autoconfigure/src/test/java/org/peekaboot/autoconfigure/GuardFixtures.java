package org.peekaboot.autoconfigure;

import java.time.Instant;
import org.peekaboot.backend.config.PeekabootPaths;
import org.peekaboot.backend.security.CredentialCache;
import org.peekaboot.backend.security.CredentialsAccess;
import org.peekaboot.backend.security.DashboardCredentials;
import org.peekaboot.backend.security.PasswordHash;

/** An application's own guard credentials and the access rule built on them, for tests that bring their own. */
final class GuardFixtures {

    private GuardFixtures() {}

    static DashboardCredentials credentials() {
        return new DashboardCredentials(
                "ops", PasswordHash.of("s3cret"), null, Instant.EPOCH, DashboardCredentials.Origin.CONFIGURED);
    }

    static CredentialsAccess access() {
        return new CredentialsAccess(credentials(), new CredentialCache(), PeekabootPaths.defaults());
    }
}
