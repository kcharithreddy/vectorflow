-- Phase 7: documents are processed in the background. status_message says why a
-- document failed (shown in the Documents list) so the uploader isn't left guessing.
ALTER TABLE documents ADD COLUMN IF NOT EXISTS status_message VARCHAR(500);
