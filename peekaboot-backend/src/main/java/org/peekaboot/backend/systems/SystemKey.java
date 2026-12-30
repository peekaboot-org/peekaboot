package org.peekaboot.backend.systems;

/**
 * The stable identity of a system within one run. The id carries a prefix naming the rule that produced it, so
 * two rules never collide on the same text.
 */
public record SystemKey(SystemKind kind, String id) {

    public static SystemKey sqlPool(String pool) {
        return new SystemKey(SystemKind.SQL, "pool:" + pool);
    }

    public static SystemKey sqlBean(String bean) {
        return new SystemKey(SystemKind.SQL, "bean:" + bean);
    }

    public static SystemKey sqlDatabase(String database) {
        return new SystemKey(SystemKind.SQL, "database:" + database);
    }

    public static SystemKey sqlProduct(String product) {
        return new SystemKey(SystemKind.SQL, "product:" + product);
    }

    public static SystemKey store(String product, String hostPort) {
        return new SystemKey(SystemKind.DATA_STORE, "hosts:" + product + "/" + hostPort);
    }

    public static SystemKey storeFactory(String product, String bean) {
        return new SystemKey(SystemKind.DATA_STORE, "factory:" + product + "/" + bean);
    }

    public static SystemKey storeProduct(String product) {
        return new SystemKey(SystemKind.DATA_STORE, "product:" + product);
    }

    public static SystemKey kafkaCluster(String id) {
        return new SystemKey(SystemKind.MESSAGING, "cluster:" + id);
    }

    public static SystemKey kafkaBootstrap(String firstServer) {
        return new SystemKey(SystemKind.MESSAGING, "bootstrap:" + firstServer);
    }

    public static SystemKey broker(String product) {
        return new SystemKey(SystemKind.MESSAGING, "product:" + product);
    }

    public static SystemKey httpKey(String configKey) {
        return new SystemKey(SystemKind.HTTP, "key:" + configKey);
    }

    public static SystemKey httpOrigin(String origin) {
        return new SystemKey(SystemKind.HTTP, "origin:" + origin);
    }

    public static SystemKey mail(String hostPort) {
        return new SystemKey(SystemKind.MAIL, "smtp:" + hostPort);
    }
}
