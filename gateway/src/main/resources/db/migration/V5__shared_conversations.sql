-- Phase 3: share a conversation through an unguessable read-only link.
ALTER TABLE conversations ADD COLUMN IF NOT EXISTS share_token VARCHAR(64);
ALTER TABLE conversations ADD COLUMN IF NOT EXISTS shared_at TIMESTAMP;
CREATE UNIQUE INDEX IF NOT EXISTS uq_conversations_share_token ON conversations (share_token) WHERE share_token IS NOT NULL;
