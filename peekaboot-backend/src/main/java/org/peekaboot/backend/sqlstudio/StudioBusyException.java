package org.peekaboot.backend.sqlstudio;

/** Another statement holds the data source; the message is shown to the user. */
public class StudioBusyException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public StudioBusyException() {
        super("Another statement is running on this data source. Wait for it to end, or cancel it.");
    }
}
