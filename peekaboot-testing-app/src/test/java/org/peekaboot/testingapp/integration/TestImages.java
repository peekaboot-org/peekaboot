package org.peekaboot.testingapp.integration;

import static java.util.Objects.requireNonNull;
import static java.util.stream.Collectors.toUnmodifiableMap;

import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.peekaboot.testsupport.Checkout;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.FileSystemResource;

/** The container images the ITs start. Those the demo runs too are read from compose.yml, so its tags are the only ones. */
public final class TestImages {

    private static final Pattern SERVICE_IMAGE = Pattern.compile("services\\.([^.]+)\\.image");

    private static final Map<String, String> COMPOSE_IMAGES = readComposeImages();

    public static final String POSTGRES = image("postgres");

    public static final String MYSQL = image("mysql");

    /** The oldest MySQL with real timings; the demo runs the newest. */
    static final String MYSQL_8_4 = "mysql:8.4.13";

    /** Not in the demo. */
    static final String MARIADB = "mariadb:13.1.2";

    public static final String REDIS = image("redis");

    static final String HTTPBIN = image("httpbin");

    static final String KAFKA = image("kafka");

    static final String MAILPIT = image("mailpit");

    private TestImages() {}

    /** Service name to image, for every service of compose.yml that names one. */
    static Map<String, String> composeImages() {
        return COMPOSE_IMAGES;
    }

    private static String image(String service) {
        String image = COMPOSE_IMAGES.get(service);
        if (image == null) {
            throw new IllegalStateException("compose.yml names no image for " + service);
        }
        return image;
    }

    private static Map<String, String> readComposeImages() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new FileSystemResource(
                Checkout.ancestorHolding(TestImages.class, "compose.yml").resolve("compose.yml")));
        Properties compose = requireNonNull(yaml.getObject(), "compose.yml read as nothing");
        return compose.stringPropertyNames().stream()
                .map(SERVICE_IMAGE::matcher)
                .filter(Matcher::matches)
                .collect(toUnmodifiableMap(match -> match.group(1), match -> compose.getProperty(match.group())));
    }
}
