-- Run in the dedicated application database as its owner after migration.
GRANT USAGE ON SCHEMA public TO sahara_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON operators, push_devices, push_queue, inbox, mail_settings, mail_queue, authenticators, reset_keys, sessions, login_limits, recovery,
    requests, request_routes, allocations, supplies, exclusions, match_queue, submissions, commands TO sahara_app;
GRANT SELECT, INSERT ON events TO sahara_app;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO sahara_app;
GRANT SELECT, INSERT ON key_check, push_identity TO sahara_app;
