package org.peekaboot.testingapp;

import jakarta.validation.constraints.Size;

/** What the person edit form submits, within the widths of the person columns. */
public record PersonForm(
        @Size(max = 100) String firstName,
        @Size(max = 100) String lastName,
        @Size(max = 255) String email) {}
