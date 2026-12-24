package org.peekaboot.autoconfigure;

import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.peekaboot.backend.sqlstudio.web.SqlStudioController;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.Assert;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

/** A servlet application whose DataSource is its driver's own, started by {@link SqlStudioAutoConfigurationTest}. */
public final class SqlStudioBareClassPathLaunch {

    private SqlStudioBareClassPathLaunch() {}

    public static void run() {
        SpringMvcAbsentLaunch.run(
                context -> {
                    context.registerBean("orders", DataSource.class, () -> {
                        JdbcDataSource orders = new JdbcDataSource();
                        orders.setURL("jdbc:h2:mem:bare");
                        return orders;
                    });
                    context.registerBean(DispatcherServletPath.class, () -> () -> "");
                    context.registerBean(SpringMvc.class);
                },
                context -> {
                    String dataSources = answer(context, "/data-sources");
                    Assert.state(dataSources.contains("\"name\":\"orders\""), "the DataSource is not listed");
                    Assert.state(dataSources.contains("\"formatter\":false"), "a formatter without Hibernate");
                    Assert.state(
                            answer(context, "/csrf").equals("{\"headerName\":null,\"token\":null}"),
                            "a token without Spring Security");
                },
                "peekaboot.enabled=true",
                "peekaboot.sql-studio.enabled=true");
    }

    private static String answer(GenericWebApplicationContext context, String route) {
        try {
            return MockMvcBuilders.webAppContextSetup(context)
                    .build()
                    .perform(MockMvcRequestBuilders.get(SqlStudioController.PATH + route)
                            .header("X-Peekaboot-Sql-Studio", "1"))
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @EnableWebMvc
    static class SpringMvc {}
}
