#!/bin/sh
set -eu

if [ -z "${TPCOWORKHUB_ADMIN_PASSWORD:-}" ]; then
  echo "TPCOWORKHUB_ADMIN_PASSWORD is required" >&2
  exit 1
fi

encoded_password="$(printf '%s' "$TPCOWORKHUB_ADMIN_PASSWORD" | base64 | tr -d '\n')"

MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql \
  --protocol=socket \
  -uroot \
  "$MYSQL_DATABASE" \
  --execute="UPDATE users
    SET password_hash = CONVERT(FROM_BASE64('$encoded_password') USING utf8mb4),
        updated_at = UNIX_TIMESTAMP(NOW()) * 1000
    WHERE username = 'admin';"
