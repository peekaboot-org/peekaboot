package org.hibernate.orm.micrometer;

/**
 * Stands in for hibernate-micrometer's binder, which this module does not depend on. Only its
 * presence matters: {@code HibernateStatisticsMetricsAutoConfiguration} steps aside where it is on
 * the class path, and the tests that need it absent filter it out.
 */
@SuppressWarnings("PMD.MissingStaticMethodInNonInstantiatableClass") // a stand-in that only has to be on the class path
public final class HibernateMetrics {

    private HibernateMetrics() {}
}
