package org.peekaboot.backend.problem;

/** The body of an error answer of Peekaboot's API, served as {@code application/problem+json}. */
public interface Problem {

    int status();
}
