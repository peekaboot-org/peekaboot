package org.peekaboot.backend.security;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.text.BannerFrame;

/**
 * What Peekaboot says about the dashboard's protection at startup, and how loudly.
 *
 * <p>Its own block rather than a section of the ApplicationReady banner: that banner logs at
 * INFO, so a warning nested inside it would be invisible to anyone running at WARN, and it
 * disappears entirely while {@code peekaboot.lifecycle.enabled} is false.
 */
public final class SecurityPosture {

    private static final String DOCS = "https://www.peekaboot.org/docs/security/";

    private static final String ERROR_PAGE_ON_A_DEPLOYMENT =
            "peekaboot.error-page.enabled=true on a deployment: any client that asks for HTML"
                    + " gets full stack traces, and no guard covers the error page.";

    private static final String ERROR_PAGE_BEHIND_THE_GUARD = "The error page shows visitors the status and path only.";

    private static final String EXCEPTION_IN_THE_TRACE = " The exception is in the request's trace.";

    public enum Level {
        WARN,
        INFO
    }

    public record Report(Level level, String text) {}

    @Nullable
    private final Report report;

    private SecurityPosture(@Nullable Report report) {
        this.report = report;
    }

    public Optional<Report> report() {
        return Optional.ofNullable(report);
    }

    /** Nothing to say: a test launch, or a local run that answers this machine only. */
    public static SecurityPosture quiet() {
        return new SecurityPosture(null);
    }

    /**
     * The operator switched the guard off on a deployment launch. One reminder, not a banner.
     *
     * @param dashboardPath where the dashboard sits below the context path, as {@code PeekabootPaths} resolves it
     */
    public static SecurityPosture disabledOnADeployment(String dashboardPath, boolean errorPageOn) {
        String text = "Peekaboot is enabled with peekaboot.security.enabled=false on a deployment."
                + " Peekaboot does not authenticate " + dashboardPath + "/**, so your application's own security"
                + " must. See " + DOCS;
        return new SecurityPosture(
                new Report(Level.WARN, errorPageOn ? text + "\n" + ERROR_PAGE_ON_A_DEPLOYMENT : text));
    }

    /**
     * The operator opened a local run to other clients and no guard stands in front of it. One
     * reminder, not a banner.
     *
     * @param dashboardPath where the dashboard sits below the context path, as {@code PeekabootPaths} resolves it
     */
    public static SecurityPosture remoteAccessOnALocalRun(String dashboardPath) {
        return new SecurityPosture(new Report(
                Level.WARN,
                "peekaboot.remote-access.enabled=true on a local run. Anyone who can reach this port reads "
                        + dashboardPath + "/** without signing in and gets the dev toolbar and the error page."
                        + " Set peekaboot.security.enabled=true to put Peekaboot's login in front. See " + DOCS));
    }

    /**
     * The guard is armed: a banner with the credentials, at WARN while the toolbar is on.
     *
     * @param dashboardPath where the dashboard sits below the context path, as {@code PeekabootPaths} resolves it
     * @param errorDetailWithheld whether the error page is registered and the guard's rule keeps its detail from visitors
     * @param tracingOn whether a trace holds the exception the page withholds
     * @param zone the time zone a stored password's date is printed in
     */
    public static SecurityPosture armed(
            String dashboardPath,
            DashboardCredentials credentials,
            @Nullable Path credentialsFile,
            boolean devToolbarOn,
            boolean errorDetailWithheld,
            boolean tracingOn,
            ZoneId zone) {

        StringBuilder report = BannerFrame.open("Peekaboot Security");
        BannerFrame.line(
                report,
                " Peekaboot requires its own HTTP Basic credentials for every " + dashboardPath + "/** request.");
        BannerFrame.line(report, " Username: " + credentials.username());
        BannerFrame.line(report, passwordLine(credentials, credentialsFile, zone));
        if (devToolbarOn) {
            BannerFrame.line(report, " The dev toolbar is on: signed-out visitors see a sign-in notice in it.");
        }
        if (errorDetailWithheld) {
            BannerFrame.line(report, " " + ERROR_PAGE_BEHIND_THE_GUARD + (tracingOn ? EXCEPTION_IN_THE_TRACE : ""));
        }
        BannerFrame.line(report, " To use your own security instead, set peekaboot.security.enabled=false: " + DOCS);
        BannerFrame.close(report);

        Level level = devToolbarOn ? Level.WARN : Level.INFO;
        return new SecurityPosture(new Report(level, report.toString()));
    }

    /** The guard is armed but the application's own access rule can show the error page's detail to visitors. */
    public SecurityPosture withErrorPageExposed() {
        Report armed = Objects.requireNonNull(report);
        return new SecurityPosture(new Report(Level.WARN, armed.text() + "\n" + ERROR_PAGE_ON_A_DEPLOYMENT));
    }

    private static String passwordLine(DashboardCredentials credentials, @Nullable Path credentialsFile, ZoneId zone) {
        return switch (credentials.origin()) {
            case CONFIGURED -> " Password: taken from peekaboot.security.password";
            case LOADED ->
                " Password: unchanged since " + LocalDate.ofInstant(credentials.createdAt(), zone) + ", hashed in "
                        + credentialsFile;
            case GENERATED ->
                " Password: " + credentials.plaintext() + "  (shown once; hashed in " + credentialsFile + ")";
            case GENERATED_UNPERSISTED ->
                credentialsFile == null
                        ? " Password: " + credentials.plaintext()
                                + "  (not saved, so it will change on the next restart - set"
                                + " peekaboot.storage.enabled=true to keep it, or peekaboot.security.password to set"
                                + " your own)"
                        : " Password: " + credentials.plaintext()
                                + "  (could not be saved, so it will change on the next restart - set"
                                + " peekaboot.security.password or make " + credentialsFile + " writable)";
        };
    }
}
