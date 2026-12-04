-- Phase 5: account management.
-- password_changed_at: tokens issued before it are rejected, so a password change or an
-- admin reset signs the account out everywhere else. last_login_at: shown on the Users page.
ALTER TABLE users ADD COLUMN IF NOT EXISTS password_changed_at TIMESTAMP;
ALTER TABLE users ADD COLUMN IF NOT EXISTS last_login_at TIMESTAMP;
