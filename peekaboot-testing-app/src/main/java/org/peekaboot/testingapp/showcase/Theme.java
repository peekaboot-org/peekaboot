package org.peekaboot.testingapp.showcase;

public enum Theme {
    START("Start here"),
    DATABASE("Database"),
    OUTBOUND_HTTP("Outbound HTTP"),
    ASYNC("Async work"),
    MESSAGING("Messaging and mail"),
    FAILURES("Failures"),
    REQUESTS("Requests"),
    BACKGROUND("Background jobs");

    private final String title;

    Theme(String title) {
        this.title = title;
    }

    public String title() {
        return title;
    }
}
