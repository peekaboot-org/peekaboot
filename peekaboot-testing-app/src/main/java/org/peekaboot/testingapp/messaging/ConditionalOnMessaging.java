package org.peekaboot.testingapp.messaging;

import static java.lang.annotation.ElementType.TYPE;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

import java.lang.annotation.Retention;
import java.lang.annotation.Target;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;

/** Kafka topics, listeners and the mail sender exist only where {@code app.messaging.enabled} is true. */
@Retention(RUNTIME)
@Target(TYPE)
@ConditionalOnBooleanProperty("app.messaging.enabled")
public @interface ConditionalOnMessaging {}
