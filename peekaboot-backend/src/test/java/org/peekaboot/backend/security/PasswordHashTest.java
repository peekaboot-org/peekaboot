package org.peekaboot.backend.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.peekaboot.backend.testsupport.Latches.awaitQuietly;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.lang.ref.WeakReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PasswordHashTest {

    /**
     * Fixed output of {@code PasswordHash.of("pinned").format()}; a hash written by an older run
     * has to stay verifiable, so this string is the on-disk format and must never be regenerated.
     */
    private static final String PINNED_ENCODING =
            "pbkdf2-sha256$210000$BLJpzweGy0jZ4WaX/4QmIQ==$28GVXiO3pjmx60VND7xjChOJMvmv7UZbMfjYO29tu30=";

    private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();

    @Test
    void matchesAcceptsThePasswordItWasBuiltFrom() {
        var hash = PasswordHash.of("correct-horse");

        assertThat(hash.matches("correct-horse")).isTrue();
    }

    @Test
    void matchesRejectsAnyOtherPassword() {
        var hash = PasswordHash.of("correct-horse");

        assertThat(hash.matches("correct-horsf")).isFalse();
        assertThat(hash.matches("")).isFalse();
    }

    @Test
    void ofSaltsEveryHashSeparately() {
        assertThat(PasswordHash.of("same").format())
                .isNotEqualTo(PasswordHash.of("same").format());
    }

    @Test
    void parseRoundTripsAFormattedHash() {
        var hash = PasswordHash.of("correct-horse");

        var parsed = PasswordHash.parse(hash.format()).orElseThrow();

        assertThat(parsed.matches("correct-horse")).isTrue();
        assertThat(parsed.format()).isEqualTo(hash.format());
    }

    @Test
    void formatNamesTheAlgorithmAndTheIterationCount() {
        assertThat(PasswordHash.of("correct-horse").format()).startsWith("pbkdf2-sha256$210000$");
    }

    @Test
    void parseRejectsAnythingItDoesNotUnderstand() {
        assertThat(PasswordHash.parse("")).isEmpty();
        assertThat(PasswordHash.parse("plaintext")).isEmpty();
        assertThat(PasswordHash.parse("pbkdf2-sha256$210000$onlythree")).isEmpty();
        assertThat(PasswordHash.parse("bcrypt$210000$c2FsdA==$aGFzaA==")).isEmpty();
        assertThat(PasswordHash.parse("pbkdf2-sha256$notanumber$c2FsdA==$aGFzaA=="))
                .isEmpty();
        assertThat(PasswordHash.parse("pbkdf2-sha256$210000$not base64!$aGFzaA=="))
                .isEmpty();
        assertThat(PasswordHash.parse("pbkdf2-sha256$210000$$aGFzaA==")).isEmpty();
        assertThat(PasswordHash.parse("pbkdf2-sha256$210000$c2FsdA==$")).isEmpty();
    }

    @Test
    void toStringRedactsTheSaltAndTheHash() {
        var hash = PasswordHash.of("correct-horse");
        var formatted = hash.format();
        var secondDollar = formatted.indexOf('$', formatted.indexOf('$') + 1);
        var thirdDollar = formatted.indexOf('$', secondDollar + 1);
        var salt = formatted.substring(secondDollar + 1, thirdDollar);
        var digest = formatted.substring(thirdDollar + 1);

        var text = hash.toString();

        assertThat(text).contains("pbkdf2-sha256").contains("210000");
        assertThat(text).doesNotContain(salt).doesNotContain(digest);
    }

    @Test
    void parseVerifiesAPinnedEncoding() {
        assertThat(PasswordHash.parse(PINNED_ENCODING).orElseThrow().matches("pinned"))
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "0", "1", "209999", "210001", "2000000000"})
    void parseRejectsAnIterationCountItDoesNotWrite(String iterations) {
        var encoded = PINNED_ENCODING.replace("$210000$", "$" + iterations + "$");

        assertThat(PasswordHash.parse(encoded)).isEmpty();
    }

    @Test
    void deferredDerivesNothingUntilItsFirstCheck() {
        var hash = PasswordHash.deferred("correct-horse");
        assertThat(hash.isDerived()).isFalse();
        hash.matches("anything");
        assertThat(hash.isDerived()).isTrue();
    }

    @Test
    void deferredRejectsAWrongFirstPasswordAndAcceptsTheRightOneAfter() {
        var hash = PasswordHash.deferred("correct-horse");
        assertThat(hash.matches("correct-horsf")).isFalse();
        assertThat(hash.matches("correct-horse")).isTrue();
        assertThat(hash.matches("correct-horsf")).isFalse();
    }

    @Test
    void deferredAcceptsTheRightFirstPasswordAndRejectsAWrongOneAfter() {
        var hash = PasswordHash.deferred("correct-horse");
        assertThat(hash.matches("correct-horse")).isTrue();
        assertThat(hash.matches("")).isFalse();
        assertThat(hash.matches(null)).isFalse();
        assertThat(hash.matches("correct-horse")).isTrue();
    }

    @Test
    void deferredFormatsAHashThatParsesAndMatches() {
        var formatted = PasswordHash.deferred("correct-horse").format();
        assertThat(formatted).startsWith("pbkdf2-sha256$210000$");
        assertThat(PasswordHash.parse(formatted).orElseThrow().matches("correct-horse"))
                .isTrue();
    }

    @Test
    void deferredToStringIsRedactedBeforeAndAfterDerivation() {
        var hash = PasswordHash.deferred("correct-horse");
        assertThat(hash).hasToString("pbkdf2-sha256$210000$<redacted>");
        hash.matches("correct-horse");
        assertThat(hash).hasToString("pbkdf2-sha256$210000$<redacted>");
    }

    /** Through format(), which derives no candidate, so a waiter burns next to no CPU. */
    @Test
    void concurrentFirstUsesShareOneDerivation() throws Exception {
        assertThat(THREADS.isCurrentThreadCpuTimeSupported()).isTrue();
        var hash = PasswordHash.deferred("correct-horse");
        var start = new CountDownLatch(1);
        var first = timedFormat(hash, start);
        var second = timedFormat(hash, start);

        start.countDown();
        var a = first.get(10, TimeUnit.SECONDS);
        var b = second.get(10, TimeUnit.SECONDS);

        assertThat(a.formatted()).isEqualTo(b.formatted());
        assertThat(Math.min(a.cpuNanos(), b.cpuNanos()))
                .as("CPU of the use that waited for the other's derivation, against the deriving one's"
                        + " (a waiter derives nothing; parallel derivations burn the same)")
                .isLessThan((long) (0.5 * Math.max(a.cpuNanos(), b.cpuNanos())));
        assertThat(hash.matches("correct-horse")).isTrue();
        assertThat(hash.matches("correct-horsf")).isFalse();
    }

    @Test
    void aCheckOnAnInterruptedThreadStillDerivesAndAnswers() throws Exception {
        var hash = PasswordHash.deferred("correct-horse");
        var check = new FutureTask<>(() -> {
            Thread.currentThread().interrupt();
            boolean matched = hash.matches("correct-horse");
            return new InterruptedCheck(matched, Thread.currentThread().isInterrupted());
        });
        Thread.ofPlatform().start(check);

        var outcome = check.get(10, TimeUnit.SECONDS);

        assertThat(outcome.matched()).isTrue();
        assertThat(outcome.stillInterrupted()).isTrue();
    }

    @SuppressWarnings("PMD.DoNotCallGarbageCollectionExplicitly") // the test is about what the collector reclaims
    @Test
    void deferredLetsGoOfThePlaintextOnceDerived() {
        var deferred = deferredWithoutKeepingThePlaintext();

        assertThat(deferred.hash().matches("correct-horse")).isTrue();
        await().until(() -> {
            System.gc();
            return deferred.plaintext().get() == null;
        });
        assertThat(deferred.hash().matches("correct-horse")).isTrue();
    }

    private static Deferred deferredWithoutKeepingThePlaintext() {
        var plaintext = new String("correct-horse".toCharArray());
        return new Deferred(PasswordHash.deferred(plaintext), new WeakReference<>(plaintext));
    }

    /** {@code hash.format()} on its own platform thread, started once {@code start} opens. */
    private static FutureTask<TimedFormat> timedFormat(PasswordHash hash, CountDownLatch start) {
        var format = new FutureTask<>(() -> {
            awaitQuietly(start);
            long before = THREADS.getCurrentThreadCpuTime();
            String formatted = hash.format();
            return new TimedFormat(formatted, THREADS.getCurrentThreadCpuTime() - before);
        });
        Thread.ofPlatform().start(format);
        return format;
    }

    private record Deferred(PasswordHash hash, WeakReference<String> plaintext) {}

    private record TimedFormat(String formatted, long cpuNanos) {}

    private record InterruptedCheck(boolean matched, boolean stillInterrupted) {}
}
