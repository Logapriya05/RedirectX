-- Seeds one benchmark user and 50,000 active links with codes bench00000 .. bench49999.
-- Run AFTER the app has started once (Flyway must have created the schema):
--   psql "$DB" -f loadtest/seed.sql
INSERT INTO users (email, password_hash) VALUES ('bench@example.com', '$2a$10$abcdefghijklmnopqrstuuJ2p7zZ6qk0kQ1H8b7F5o3y9wXc1E2a')
ON CONFLICT DO NOTHING;
INSERT INTO links (owner_id, short_code, destination_url, status)
SELECT (SELECT id FROM users WHERE email = 'bench@example.com'),
       'bench' || lpad(g::text, 5, '0'),
       'https://example.com/landing/' || g,
       'ACTIVE'
FROM generate_series(0, 49999) g
ON CONFLICT (short_code) DO NOTHING;
