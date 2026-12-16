package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

import java.sql.Connection;
import java.sql.SQLException;

// MySQL 8.0.16+ (enforced CHECK, functional indexes, atomic InnoDB DDL).
public final class V3__single_admin extends BaseJavaMigration {
    @Override public boolean canExecuteInTransaction() { return false; }

    private static boolean exists(Connection db, String sql) throws SQLException {
        try (var stmt = db.createStatement(); var result = stmt.executeQuery(sql)) {
            return result.next();
        }
    }

    @Override
    public void migrate(Context context) throws SQLException {
        Connection db = context.getConnection();
        if (!exists(db, "SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() "
                + "AND table_name='users' AND engine='InnoDB'")) {
            throw new SQLException("V3 requires an InnoDB users table");
        }
        boolean hasRole = exists(db, "SELECT 1 FROM information_schema.columns "
                + "WHERE table_schema=DATABASE() AND table_name='users' AND column_name='role'");
        String valid = "role IS NOT NULL AND CAST(role AS BINARY) IN (_binary'USER', _binary'ADMIN')";
        if (hasRole) {
            if (exists(db, "SELECT 1 FROM users WHERE NOT (" + valid + ") LIMIT 1")) {
                throw new SQLException("V3 stopped: invalid user role");
            }
            if (exists(db, "SELECT 1 FROM users WHERE role='ADMIN' LIMIT 1 OFFSET 1")) {
                throw new SQLException("V3 stopped: multiple administrators");
            }
        }
        // Do not modify a pre-existing role or skip objects with conflicting names.
        String column = hasRole ? "" : "ADD COLUMN role VARCHAR(20) NOT NULL DEFAULT 'USER', ";
        try (var stmt = db.createStatement()) {
            stmt.execute("ALTER TABLE users " + column
                    + "ADD CONSTRAINT chk_users_role CHECK (" + valid + ") ENFORCED, "
                    + "ADD UNIQUE INDEX uq_users_single_admin ((CASE WHEN role='ADMIN' THEN 1 ELSE NULL END))");
        }
    }
}
