package org.peekaboot.backend.systems;

/**
 * One system of a run with its final name.
 *
 * @param namedFrom which piece of the system's identity gave the name; a name a clash extended keeps its origin
 * @param details what the configuration and the spans say, the configuration's value where both do
 * @param declared whether the configuration names the system
 */
public record CatalogueEntry(
        SystemKey key, String name, NamedFrom namedFrom, SystemDetails details, boolean declared) {}
