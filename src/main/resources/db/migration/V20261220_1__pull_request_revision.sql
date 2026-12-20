ALTER TABLE pull_request_records ADD COLUMN head_sha VARCHAR(64);
ALTER TABLE pull_request_records ADD COLUMN base_sha VARCHAR(64);
ALTER TABLE pull_request_records ADD COLUMN github_updated_at TIMESTAMP WITH TIME ZONE;
