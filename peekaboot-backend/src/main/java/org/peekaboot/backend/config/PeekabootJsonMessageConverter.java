package org.peekaboot.backend.config;

import java.io.IOException;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.peekaboot.backend.sqlstudio.web.RunRequest;
import org.springframework.core.ResolvableType;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;

/**
 * Serialises Peekaboot's own response types with {@link PeekabootJson#MAPPER}, registered
 * ahead of the application's converters by {@link PeekabootWebConfig}. Spring MVC picks a
 * converter per return value, not per controller, so the scope is the value's package:
 * every Peekaboot controller returns a Peekaboot type and nothing else does. It reads the
 * request bodies of SQL Studio alone, the only endpoints that take one.
 */
final class PeekabootJsonMessageConverter extends JacksonJsonHttpMessageConverter {

    private static final String PEEKABOOT_PACKAGE_PREFIX = "org.peekaboot.backend.";

    private static final String REQUEST_BODY_PACKAGE = RunRequest.class.getPackageName();

    PeekabootJsonMessageConverter() {
        super(PeekabootJson.MAPPER);
    }

    @Override
    public boolean canRead(ResolvableType type, MediaType mediaType) {
        Class<?> body = type.resolve();
        return body != null && REQUEST_BODY_PACKAGE.equals(body.getPackageName()) && super.canRead(type, mediaType);
    }

    /** Says nothing of what Jackson found: its message quotes the body, and Spring logs it, under DevTools at WARN. */
    @Override
    @SuppressWarnings("PMD.PreserveStackTrace")
    public Object read(ResolvableType type, HttpInputMessage inputMessage, @Nullable Map<String, Object> hints)
            throws IOException {
        try {
            return super.read(type, inputMessage, hints);
        } catch (HttpMessageNotReadableException e) {
            throw new HttpMessageNotReadableException("Not the JSON this endpoint takes", inputMessage);
        }
    }

    @Override
    public boolean canWrite(ResolvableType type, Class<?> clazz, MediaType mediaType) {
        return clazz != null
                && clazz.getPackageName().startsWith(PEEKABOOT_PACKAGE_PREFIX)
                && super.canWrite(type, clazz, mediaType);
    }
}
