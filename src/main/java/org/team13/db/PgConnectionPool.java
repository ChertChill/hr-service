package org.team13.db;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.ConnectionEvent;
import javax.sql.ConnectionEventListener;
import javax.sql.PooledConnection;
import org.postgresql.ds.PGPooledConnection;

final class PgConnectionPool implements AutoCloseable {
    private static final long WAIT_TIMEOUT = TimeUnit.SECONDS.toNanos(30);
    private static final long VALIDATE_AFTER = TimeUnit.SECONDS.toNanos(1);

    private record IdleConnection(PooledConnection connection, long returnedAt) {}

    private final String url;
    private final String user;
    private final String password;
    private final int maxConnections;
    private final Deque<IdleConnection> idle = new ArrayDeque<>();
    private int size;
    private boolean closed;

    PgConnectionPool(String url, String user, String password, int maxConnections) {
        this.url = url;
        this.user = user;
        this.password = password;
        this.maxConnections = maxConnections;
    }

    Connection connect() throws SQLException {
        long deadline = System.nanoTime() + WAIT_TIMEOUT;
        while (true) {
            IdleConnection cached = reserve(deadline);
            PooledConnection pooled = cached == null ? null : cached.connection();
            try {
                if (pooled == null) {
                    pooled =
                            new PGPooledConnection(
                                    DriverManager.getConnection(url, user, password), true);
                }
                Connection connection = pooled.getConnection();
                if (cached != null
                        && (connection.isClosed()
                                || (System.nanoTime() - cached.returnedAt() >= VALIDATE_AFTER
                                        && !connection.isValid(2)))) {
                    discard(pooled);
                    continue;
                }
                Lease lease = new Lease(pooled);
                synchronized (this) {
                    requireOpen();
                    pooled.addConnectionEventListener(lease);
                }
                return lease.wrap(connection);
            } catch (SQLException failure) {
                discard(pooled);
                if (cached == null) {
                    throw failure;
                }
            } catch (RuntimeException | Error failure) {
                discard(pooled);
                throw failure;
            }
        }
    }

    // A null result reserves capacity for a new physical connection.
    private synchronized IdleConnection reserve(long deadline) throws SQLException {
        while (!closed && idle.isEmpty() && size == maxConnections) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new SQLTransientConnectionException(
                        "Истекло время ожидания соединения с PostgreSQL");
            }
            try {
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new SQLTransientConnectionException(
                        "Ожидание соединения прервано", interrupted);
            }
        }
        requireOpen();
        IdleConnection cached = idle.pollFirst();
        if (cached == null) {
            size++;
        }
        return cached;
    }

    private void requireOpen() throws SQLException {
        if (closed) {
            throw new SQLException("Пул соединений закрыт");
        }
    }

    private void recycle(PooledConnection connection) {
        synchronized (this) {
            if (!closed) {
                idle.addLast(new IdleConnection(connection, System.nanoTime()));
                notifyAll();
                return;
            }
        }
        discard(connection);
    }

    private void discard(PooledConnection connection) {
        try {
            if (connection != null) {
                connection.close();
            }
        } catch (SQLException failure) {
            System.getLogger(PgConnectionPool.class.getName())
                    .log(
                            System.Logger.Level.WARNING,
                            "Не удалось закрыть соединение с PostgreSQL",
                            failure);
        } finally {
            synchronized (this) {
                size--;
                notifyAll();
            }
        }
    }

    @Override
    public void close() {
        Deque<IdleConnection> toClose;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            toClose = new ArrayDeque<>(idle);
            idle.clear();
            notifyAll();
        }
        for (IdleConnection entry : toClose) {
            discard(entry.connection());
        }
    }

    private final class Lease implements ConnectionEventListener {
        private final PooledConnection connection;
        private final AtomicBoolean released = new AtomicBoolean();

        Lease(PooledConnection connection) {
            this.connection = connection;
        }

        Connection wrap(Connection logical) {
            return (Connection)
                    Proxy.newProxyInstance(
                            PgConnectionPool.class.getClassLoader(),
                            new Class<?>[] {Connection.class},
                            (proxy, method, arguments) -> {
                                switch (method.getName()) {
                                    case "close":
                                        try {
                                            logical.close();
                                        } catch (SQLException failure) {
                                            // A failed rollback during close can prevent pgJDBC
                                            // from sending its close event.
                                            release(false);
                                            throw failure;
                                        }
                                        return null;
                                    case "equals":
                                        return proxy == arguments[0];
                                    case "hashCode":
                                        return System.identityHashCode(proxy);
                                    default:
                                        try {
                                            return method.invoke(logical, arguments);
                                        } catch (InvocationTargetException failure) {
                                            throw failure.getCause();
                                        }
                                }
                            });
        }

        @Override
        public void connectionClosed(ConnectionEvent event) {
            release(true);
        }

        @Override
        public void connectionErrorOccurred(ConnectionEvent event) {
            release(false);
        }

        private void release(boolean reusable) {
            if (!released.compareAndSet(false, true)) {
                return;
            }
            connection.removeConnectionEventListener(this);
            if (reusable) {
                recycle(connection);
            } else {
                discard(connection);
            }
        }
    }
}
