package ca.fleetops.testsupport;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import javax.sql.DataSource;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * TEST ONLY (G-5 performance, #94): counts the SQL statements the API prepares while it answers HTTP requests, so a
 * test can prove a request makes a fixed number of queries whatever the data size. Import it into one test class
 * ({@code @Import(QueryCounter.class)}); it wraps that context's connection pool and changes nothing else.
 *
 * <p>Only statements prepared on the server's request threads count, not the test's own setup (which uses its own
 * administrator connection) or background work.
 */
@TestConfiguration(proxyBeanMethods = false)
public class QueryCounter {

    private static final AtomicLong STATEMENTS = new AtomicLong();
    private static final Set<String> COUNTED = Set.of("prepareStatement", "prepareCall", "createStatement");

    /** Starts counting from zero. */
    public static void reset() {
        STATEMENTS.set(0);
    }

    /** Statements prepared on request threads since the last {@link #reset()}. */
    public static long count() {
        return STATEMENTS.get();
    }

    private static boolean onRequestThread() {
        String name = Thread.currentThread().getName();
        return name.contains("tomcat-handler") || name.contains("http-nio");
    }

    @Bean
    static BeanPostProcessor countingDataSource() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String name) {
                return bean instanceof DataSource source && !(bean instanceof Counting) ? new Counting(source) : bean;
            }
        };
    }

    /** The pool, with every connection it hands out wrapped to count statements. Closing it closes the pool. */
    static final class Counting extends DelegatingDataSource implements AutoCloseable {

        Counting(DataSource target) {
            super(target);
        }

        @Override
        public Connection getConnection() throws SQLException {
            return counting(super.getConnection());
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return counting(super.getConnection(username, password));
        }

        @Override
        public void close() throws Exception {
            if (getTargetDataSource() instanceof AutoCloseable closeable) {
                closeable.close();
            }
        }

        private static Connection counting(Connection target) {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                    (proxy, method, args) -> {
                        if (COUNTED.contains(method.getName()) && onRequestThread()) {
                            STATEMENTS.incrementAndGet();
                        }
                        try {
                            return method.invoke(target, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }
    }
}
