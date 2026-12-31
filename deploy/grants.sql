-- Run in the dedicated application database as its owner after migration.
GRANT USAGE ON SCHEMA public TO sahara_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON operators, inbox, mail_settings, mail_queue, authenticators, reset_keys, sessions, login_limits, recovery,
    requests, allocations, supplies, exclusions, match_queue, submissions, commands TO sahara_app;
GRANT SELECT, INSERT ON events TO sahara_app;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO sahara_app;
GRANT SELECT, INSERT ON key_check TO sahara_app;
