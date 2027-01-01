\getenv owner_password OWNER_PASSWORD
\getenv app_password APP_PASSWORD
CREATE EXTENSION IF NOT EXISTS postgis;
CREATE EXTENSION IF NOT EXISTS btree_gist;
CREATE ROLE sahara_owner LOGIN PASSWORD :'owner_password';
CREATE ROLE sahara_app LOGIN PASSWORD :'app_password';
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO sahara_owner;
