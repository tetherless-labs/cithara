#!/bin/sh
# Entrypoint wrapper for the Ampache test container (DOCKER-008); mounted
# read-only by compose.yaml, runs INSIDE the container (POSIX sh).
#
# 1. The database password. The image's two install scripts need the same
#    database password at the first start (docker-entrypoint.sh runs run.sh,
#    which runs create_mysql_admin_user.sh and install.sh; read in the image).
#    With the image default MYSQL_PASS="**Random**" each script draws its own
#    password and the installer cannot connect; DB_USER=root is no way out
#    either, because install.sh then still demands a password for the Ampache
#    database user ("Missing password for Ampache database user", observed).
#    Compose cannot draw a random value and up.sh runs nothing before Compose,
#    so the password is drawn here, once per container start, and never leaves
#    the container: it is not an Ampache account, and the database is not
#    reachable from outside (point 2). On a later start the database and the
#    Ampache configuration already exist in the volumes and no script reads it.
#    (create_mysql_admin_user.sh prints it into the container log: see the
#    log-privacy notes in init.sh.) Setting AMPACHE_DB_PASSWORD in .env pins it.
#
# 2. The database stays local. /etc/mysql is a declared volume of the image;
#    it is bind-mounted (compose.yaml) so that no anonymous volume survives
#    down.sh, which hides the image's own /etc/mysql, among it 50-server.cnf
#    with "bind-address = 127.0.0.1" (observed by starting the image without
#    the mount). Without it MariaDB listens on every interface of the Compose
#    network. This file restores the intent with the stronger skip-networking:
#    Apache, PHP and bin/cli reach the database through its Unix socket
#    ("DB_HOST=localhost"), nothing else needs TCP.
set -e

if [ -z "${MYSQL_PASS:-}" ] || [ "$MYSQL_PASS" = "**Random**" ]; then
  # pwgen is in the image (install.sh uses it): -s secure, alphanumeric only.
  MYSQL_PASS="$(pwgen -s 24 1)"
  export MYSQL_PASS
fi

if [ ! -f /etc/mysql/my.cnf ]; then
  printf '[mysqld]\nskip-networking\n' >/etc/mysql/my.cnf
fi

exec docker-entrypoint.sh "$@"
