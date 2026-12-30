package org.peekaboot.backend.systems;

/** Which piece of a system's identity gave it its name. */
public enum NamedFrom {
    POOL,
    BEAN,
    DATABASE,
    PRODUCT,
    CONFIG_KEY,
    HOST,
    CLUSTER,
    BOOTSTRAP_SERVER
}
