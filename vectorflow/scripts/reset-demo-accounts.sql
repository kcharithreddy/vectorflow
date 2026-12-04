-- Restore the local demo accounts after production mode (DEMO_ACCOUNTS=false) locked them.
-- Only for local use: never run this on a public deployment.
--   admin@vectorflow.dev  / admin123
--   editor@vectorflow.dev / editor123
UPDATE users SET password_hash = '$2b$10$qOMGHOlV1OolrpqxGSKHWeIKhZnuH20Cf7Zv.d2f7deWR1ah2.XRy', role = 'ADMIN'
WHERE email = 'admin@vectorflow.dev';
UPDATE users SET password_hash = '$2b$10$WizhhwtZ5WAcgO2uZATF8eGMuP8KlvCwvtHKKywyzc3ttXwEfQzgO', role = 'EDITOR'
WHERE email = 'editor@vectorflow.dev';
