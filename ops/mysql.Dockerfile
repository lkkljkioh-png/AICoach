FROM mysql:8.4@sha256:40cbe63f35f4ebcf8261d4bf3eceabce8a7d0043fef38b36315206a0c91a60ea
# No interactive MySQL Shell or root-to-mysql transition in this image.
RUN rpm -e mysql-shell && unlink /usr/local/bin/gosu && test ! -e /usr/bin/mysqlsh
USER mysql
