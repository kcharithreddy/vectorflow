-- Phase 3: thumbs up / down on assistant answers.
ALTER TABLE messages ADD COLUMN IF NOT EXISTS feedback SMALLINT CHECK (feedback IN (-1, 1));
ALTER TABLE messages ADD COLUMN IF NOT EXISTS feedback_note VARCHAR(500);
ALTER TABLE messages ADD COLUMN IF NOT EXISTS feedback_at TIMESTAMP;
CREATE INDEX IF NOT EXISTS idx_messages_feedback ON messages (feedback) WHERE feedback IS NOT NULL;
