-- Video staging is bounded, private and separate from the confirmed-crop queue.
CREATE TABLE IF NOT EXISTS videos (
  id TEXT PRIMARY KEY CHECK(length(id)=32),
  token_hash TEXT NOT NULL CHECK(length(token_hash)=64),
  sha256 TEXT NOT NULL CHECK(length(sha256)=64),
  bytes INTEGER NOT NULL CHECK(bytes BETWEEN 32 AND 67108864),
  duration_ms INTEGER NOT NULL CHECK(duration_ms>0),
  trace TEXT,
  trace_sha256 TEXT NOT NULL CHECK(length(trace_sha256)=64),
  trace_bytes INTEGER NOT NULL CHECK(trace_bytes BETWEEN 1 AND 225280),
  chunk_count INTEGER NOT NULL CHECK(chunk_count BETWEEN 1 AND 64),
  day TEXT NOT NULL,
  source_day TEXT NOT NULL,
  arrived INTEGER NOT NULL,
  expires INTEGER NOT NULL,
  state TEXT NOT NULL CHECK(state IN ('uploading','queued','stored','aborted')),
  delivered INTEGER
);
CREATE INDEX IF NOT EXISTS videos_state ON videos(state,arrived);
CREATE INDEX IF NOT EXISTS videos_day ON videos(day,source_day);
CREATE TABLE IF NOT EXISTS video_chunks (
  video_id TEXT NOT NULL REFERENCES videos(id) ON DELETE CASCADE,
  idx INTEGER NOT NULL CHECK(idx BETWEEN 0 AND 63),
  bytes INTEGER NOT NULL CHECK(bytes BETWEEN 1 AND 1048576),
  sha256 TEXT NOT NULL CHECK(length(sha256)=64),
  payload BLOB NOT NULL,
  PRIMARY KEY(video_id,idx)
);
