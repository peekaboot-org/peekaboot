package org.peekaboot.backend.sqlstudio;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Called from SQL: holds the statement until the test opens it. */
public final class Gate {

    private static volatile CountDownLatch entered = new CountDownLatch(1);
    private static volatile CountDownLatch opened = new CountDownLatch(1);

    private Gate() {}

    public static int pause() throws InterruptedException {
        entered.countDown();
        if (!opened.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException("never opened");
        }
        return 1;
    }

    public static void reset() {
        entered = new CountDownLatch(1);
        opened = new CountDownLatch(1);
    }

    public static void awaitEntered() throws InterruptedException {
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
    }

    public static boolean wasEntered() {
        return entered.getCount() == 0;
    }

    public static void open() {
        opened.countDown();
    }
}
