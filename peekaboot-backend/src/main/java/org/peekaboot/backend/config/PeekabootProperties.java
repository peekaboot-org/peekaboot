package org.peekaboot.backend.config;

import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

@ConfigurationProperties(prefix = "peekaboot")
public class PeekabootProperties {

    /**
     * The master switch for the dashboard, its API and Peekaboot's own defaults. On for a local run from an IDE,
     * spring-boot:run or bootRun, off on a deployment or in a test. An explicit setting wins.
     */
    private Boolean enabled;

    private DevToolbar devToolbar = new DevToolbar();

    private Unmasking unmasking = new Unmasking();

    private Masking masking = new Masking();

    private Storage storage = new Storage();

    private Lifecycle lifecycle = new Lifecycle();

    private Security security = new Security();

    private ErrorPage errorPage = new ErrorPage();

    private StackTrace stackTrace = new StackTrace();

    private Health health = new Health();

    private SqlStudio sqlStudio = new SqlStudio();

    private ReverseDns reverseDns = new ReverseDns();

    public boolean isEnabled() {
        return Boolean.TRUE.equals(enabled);
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public DevToolbar getDevToolbar() {
        return devToolbar;
    }

    public void setDevToolbar(DevToolbar devToolbar) {
        this.devToolbar = devToolbar;
    }

    public Unmasking getUnmasking() {
        return unmasking;
    }

    public void setUnmasking(Unmasking unmasking) {
        this.unmasking = unmasking;
    }

    public Masking getMasking() {
        return masking;
    }

    public void setMasking(Masking masking) {
        this.masking = masking;
    }

    public Storage getStorage() {
        return storage;
    }

    public void setStorage(Storage storage) {
        this.storage = storage;
    }

    public Lifecycle getLifecycle() {
        return lifecycle;
    }

    public void setLifecycle(Lifecycle lifecycle) {
        this.lifecycle = lifecycle;
    }

    public Security getSecurity() {
        return security;
    }

    public void setSecurity(Security security) {
        this.security = security;
    }

    public ErrorPage getErrorPage() {
        return errorPage;
    }

    public void setErrorPage(ErrorPage errorPage) {
        this.errorPage = errorPage;
    }

    public StackTrace getStackTrace() {
        return stackTrace;
    }

    public void setStackTrace(StackTrace stackTrace) {
        this.stackTrace = stackTrace;
    }

    public Health getHealth() {
        return health;
    }

    public void setHealth(Health health) {
        this.health = health;
    }

    public SqlStudio getSqlStudio() {
        return sqlStudio;
    }

    public void setSqlStudio(SqlStudio sqlStudio) {
        this.sqlStudio = sqlStudio;
    }

    public ReverseDns getReverseDns() {
        return reverseDns;
    }

    public void setReverseDns(ReverseDns reverseDns) {
        this.reverseDns = reverseDns;
    }

    public static class DevToolbar {

        /** Injects the dev toolbar into HTML responses. On for a local run, off on a deployment or in a test. */
        private Boolean enabled;

        public boolean isEnabled() {
            return Boolean.TRUE.equals(enabled);
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    public static class Unmasking {

        /**
         * Allows the dashboard to show the insights response's masked values unmasked: the
         * environment, config, build info, health details and datasource properties. Only
         * /api/actuator/all/insights takes the unmask query parameter; while this is false, no
         * request obtains unmasked values, whatever it asks for.
         */
        private boolean enabled = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    public static class Masking {

        /**
         * Request headers whose whole value is masked, matched by exact name in any case. They
         * carry a client's address behind a proxy or CDN. A list you set replaces this one, and
         * an empty list masks none of them. Headers masked for their name, such as Authorization
         * or Cookie, stay masked whatever this list says.
         */
        private List<String> requestHeaders = List.of(
                "X-Forwarded-For",
                "X-Real-IP",
                "Forwarded",
                "CF-Connecting-IP",
                "CF-Connecting-IPv6",
                "Cf-Pseudo-IPv4",
                "True-Client-IP",
                "X-Client-IP",
                "X-Cluster-Client-IP",
                "Fastly-Client-IP",
                "Fly-Client-IP",
                "X-Original-Forwarded-For",
                "X-Envoy-External-Address");

        public List<String> getRequestHeaders() {
            return requestHeaders;
        }

        public void setRequestHeaders(List<String> requestHeaders) {
            this.requestHeaders = requestHeaders;
        }
    }

    /**
     * Where Peekaboot keeps the state it wants to survive a restart, and whether it
     * keeps any at all: the trace journal and the insights history.
     */
    public static class Storage {

        /** Whether anything is written to disk at all. On for a local run, off on a deployment or in a test. */
        private Boolean enabled;

        /**
         * Where the persisted files live; unset resolves to ${user.home}/.peekaboot/ followed by
         * the application's groupId.artifactId, an explicit value is used verbatim with no
         * per-application subdirectory appended.
         */
        private String dir;

        private Traces traces = new Traces();

        private Insights insights = new Insights();

        public boolean isEnabled() {
            return Boolean.TRUE.equals(enabled);
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getDir() {
            return dir;
        }

        public void setDir(String dir) {
            this.dir = dir;
        }

        public Traces getTraces() {
            return traces;
        }

        public void setTraces(Traces traces) {
            this.traces = traces;
        }

        public Insights getInsights() {
            return insights;
        }

        /** Rejected when null, so a programmatic caller fails by name instead of on a dereference later. */
        public void setInsights(Insights insights) {
            if (insights == null) {
                throw new IllegalArgumentException("peekaboot.storage.insights must not be null");
            }
            this.insights = insights;
        }

        /**
         * The trace journal, which keeps traces and their logs across restarts while storage is on.
         * PeekabootTracingAutoConfiguration reads {@code enabled} through its condition; it is bound
         * here as well so it carries configuration metadata and appears on the Config tab.
         */
        public static class Traces {

            /** Whether traces and their logs survive a restart while storage is on. */
            private boolean enabled = true;

            /**
             * How often the trace journal is handed to the operating system, without an fsync. A crash usually
             * loses the last interval, and everything since the start while the application is still starting
             * or restoring its traces.
             */
            private Duration flushInterval = Duration.ofSeconds(1);

            /** The journal size past which it is folded into the snapshot. */
            private DataSize maxJournalSize = DataSize.ofMegabytes(64);

            public boolean isEnabled() {
                return enabled;
            }

            public void setEnabled(boolean enabled) {
                this.enabled = enabled;
            }

            public Duration getFlushInterval() {
                return flushInterval;
            }

            /** Rejected unless positive while binding, since a zero cadence would spin the writer. */
            public void setFlushInterval(Duration flushInterval) {
                if (flushInterval == null || flushInterval.isZero() || flushInterval.isNegative()) {
                    throw new IllegalArgumentException("peekaboot.storage.traces.flush-interval must be positive ("
                            + flushInterval + " configured)");
                }
                this.flushInterval = flushInterval;
            }

            public DataSize getMaxJournalSize() {
                return maxJournalSize;
            }

            /** Rejected unless positive while binding, since an empty limit would fold on every line. */
            public void setMaxJournalSize(DataSize maxJournalSize) {
                if (maxJournalSize == null || maxJournalSize.toBytes() <= 0) {
                    throw new IllegalArgumentException("peekaboot.storage.traces.max-journal-size must be positive ("
                            + maxJournalSize + " configured)");
                }
                this.maxJournalSize = maxJournalSize;
            }
        }

        /** The insights history, which keeps the charts across restarts while storage is on. */
        public static class Insights {

            /** How often the insights history is written. A crash loses at most this much, a normal shutdown nothing. */
            private Duration interval = Duration.ofMinutes(1);

            /** How old an insights snapshot may be and still be loaded; unset, the coarsest level's span (interval x size). */
            private @Nullable Duration maxAge;

            public Duration getInterval() {
                return interval;
            }

            /** Rejected unless a positive whole number of milliseconds, since the writer schedules in whole milliseconds. */
            public void setInterval(Duration interval) {
                if (!Durations.isWholePositiveMillis(interval)) {
                    throw new IllegalArgumentException("peekaboot.storage.insights.interval must be a positive whole"
                            + " number of milliseconds (" + interval + " configured)");
                }
                this.interval = interval;
            }

            public @Nullable Duration getMaxAge() {
                return maxAge;
            }

            /** Rejected when zero or negative, since no snapshot is that young. */
            public void setMaxAge(@Nullable Duration maxAge) {
                if (maxAge != null && (maxAge.isZero() || maxAge.isNegative())) {
                    throw new IllegalArgumentException(
                            "peekaboot.storage.insights.max-age must be positive (" + maxAge + " configured)");
                }
                this.maxAge = maxAge;
            }
        }
    }

    /**
     * The switch PeekabootLifecycleAutoConfiguration reads through its condition before
     * any Peekaboot bean exists; bound here as well so it carries configuration metadata
     * and appears on the dashboard's own Config tab.
     */
    public static class Lifecycle {

        /** Enables the application-ready startup summary, the matching shutdown summary and the run history behind the Lifecycle tab. */
        private boolean enabled = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    /**
     * The credentials of Peekaboot's own {@code /peekaboot/**} guard. Everything here is unset by default.
     */
    public static class Security {

        /**
         * Whether Peekaboot requires its own HTTP Basic credentials for every /peekaboot/** request. On for a
         * deployment, off for a local run or a test.
         */
        private Boolean enabled;

        /** Unset derives the username from the build's artifact id or the application name, plus -admin. */
        private String username;

        /**
         * Unset generates a password on a local run or a test and persists its hash. A deployment
         * with the guard on does not start without it. A password must not contain ${, which Boot leaves of
         * a placeholder whose variable is not set: any launch with the guard on refuses it. An explicit
         * value is never written to disk.
         */
        private String password;

        /** Unset resolves to security.properties beside Peekaboot's other state. */
        private String credentialsFile;

        public boolean isEnabled() {
            return Boolean.TRUE.equals(enabled);
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public String getCredentialsFile() {
            return credentialsFile;
        }

        public void setCredentialsFile(String credentialsFile) {
            this.credentialsFile = credentialsFile;
        }
    }

    /**
     * Peekaboot's own error page, which replaces Spring Boot's whitelabel page while the
     * application brings no error page of its own, and the application's own page where
     * {@code override} is set. Defaulted from the launch context like {@code peekaboot.enabled},
     * since the page shows the exception and its stack trace.
     */
    public static class ErrorPage {

        /**
         * Renders the failing request, the exception and its stack trace where Boot would render the whitelabel page,
         * or the application's own page where override is set. On for a local run, off on a deployment or in a test.
         */
        private Boolean enabled;

        /** Renders Peekaboot's page even where the application brings an error page of its own. */
        private boolean override = false;

        public boolean isEnabled() {
            return Boolean.TRUE.equals(enabled);
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isOverride() {
            return override;
        }

        public void setOverride(boolean override) {
            this.override = override;
        }
    }

    /**
     * How Peekaboot renders a stack trace, on the error page and in captured logs alike. Folding
     * decides only what is shown first: the whole trace is always present and one control reveals
     * it.
     */
    public static class StackTrace {

        /** Hides frames matching exclude behind a disclosure; on everywhere, since one control reveals them. */
        private boolean fold = true;

        /**
         * Frames to hide, matched as a substring of the whole frame line the way Logback matches
         * the exclusions in logging.exception-conversion-word. A non-empty list replaces the
         * resolved list; left unset or empty, the exclusions from that conversion word apply, and
         * failing that a built-in list of reflection, container and framework packages.
         */
        private List<String> exclude = List.of();

        public boolean isFold() {
            return fold;
        }

        public void setFold(boolean fold) {
            this.fold = fold;
        }

        public List<String> getExclude() {
            return exclude;
        }

        public void setExclude(List<String> exclude) {
            this.exclude = exclude;
        }
    }

    public static class Health {

        /**
         * Answers 503 while an insights problem of severity error is current, whatever the health
         * status. Off: only the health status decides the code.
         */
        private boolean failOnProblems = false;

        public boolean isFailOnProblems() {
            return failOnProblems;
        }

        public void setFailOnProblems(boolean failOnProblems) {
            this.failOnProblems = failOnProblems;
        }

        /**
         * How long the health report waits for the application's health checks. A check still
         * running then reads DOWN and is left to finish, and its answer is logged.
         */
        private Duration timeout = Duration.ofSeconds(10);

        public Duration getTimeout() {
            return timeout;
        }

        /** Rejected unless positive while binding, since a deadline of nothing would report every check DOWN. */
        public void setTimeout(Duration timeout) {
            if (timeout == null || timeout.isZero() || timeout.isNegative()) {
                throw new IllegalArgumentException(
                        "peekaboot.health.timeout must be positive (" + timeout + " configured)");
            }
            this.timeout = timeout;
        }
    }

    /** The dashboard's tab that runs SQL. Defaulted from the launch context like {@code peekaboot.enabled}. */
    public static class SqlStudio {

        /**
         * Lets whoever reaches the dashboard run SQL on the application's data sources and see the results unmasked.
         * On for a local run, off on a deployment or in a test.
         */
        private Boolean enabled;

        /** How long one statement may run before it is cancelled. */
        private Duration timeout = Duration.ofSeconds(30);

        public boolean isEnabled() {
            return Boolean.TRUE.equals(enabled);
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getTimeout() {
            return timeout;
        }

        /** Rejected unless positive while binding, since a driver reads zero as no timeout at all. */
        public void setTimeout(Duration timeout) {
            if (timeout == null || timeout.isZero() || timeout.isNegative()) {
                throw new IllegalArgumentException(
                        "peekaboot.sql-studio.timeout must be positive (" + timeout + " configured)");
            }
            this.timeout = timeout;
        }
    }

    /** The names the dashboard shows beside an address: the machine's own on the Overview tab and the callers' on the Systems tab. */
    public static class ReverseDns {

        /**
         * Looks up the names of the addresses the dashboard shows, in the background. Off: every
         * address is shown without names, and Peekaboot asks DNS nothing.
         */
        private boolean enabled = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }
}
