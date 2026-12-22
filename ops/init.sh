#!/bin/sh
set -eu
for value in "$DB_PASSWORD" "$MIGRATION_PASSWORD"; do
  case "$value" in ''|*[!a-f0-9]*) exit 1;; esac
  test "${#value}" -ge 48
done
MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot <<SQL
CREATE USER 'runtime'@'%' IDENTIFIED BY '$DB_PASSWORD' REQUIRE SSL;
GRANT SELECT, INSERT, UPDATE, DELETE ON aicoach.* TO 'runtime'@'%';
CREATE USER 'migration'@'%' IDENTIFIED BY '$MIGRATION_PASSWORD' REQUIRE SSL;
GRANT ALL ON aicoach.* TO 'migration'@'%';
SQL
