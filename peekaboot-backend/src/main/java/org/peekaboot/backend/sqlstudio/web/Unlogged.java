package org.peekaboot.backend.sqlstudio.web;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import org.jspecify.annotations.Nullable;

/**
 * SQL or what a database answered, in JSON the bare value. Spring MVC logs the text of what it reads and writes at
 * DEBUG, and this one does not tell.
 */
public record Unlogged<T>(@JsonValue @Nullable T value) {

    // the annotation is for the constructor, or Jackson expects an object with a value property
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public Unlogged {}

    @Override
    public String toString() {
        return "(not logged)";
    }
}
