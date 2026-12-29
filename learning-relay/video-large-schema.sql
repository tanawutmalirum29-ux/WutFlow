CREATE TABLE IF NOT EXISTS large_videos (
 id TEXT PRIMARY KEY CHECK(length(id)=32),
 token_hash TEXT NOT NULL CHECK(length(token_hash)=64),
 sha256 TEXT NOT NULL CHECK(length(sha256)=64),
 bytes INTEGER NOT NULL CHECK(bytes>=32),
 duration_ms INTEGER NOT NULL CHECK(duration_ms>0),
 trace TEXT, trace_sha256 TEXT NOT NULL, trace_bytes INTEGER NOT NULL,
 chunk_count INTEGER NOT NULL CHECK(chunk_count>0),
 day TEXT NOT NULL, source_day TEXT NOT NULL, arrived INTEGER NOT NULL, expires INTEGER NOT NULL,
 state TEXT NOT NULL CHECK(state IN ('uploading','queued','cleanup','stored','aborting','aborted')),
 delivered INTEGER
);
CREATE INDEX IF NOT EXISTS large_video_state ON large_videos(state,arrived);
CREATE INDEX IF NOT EXISTS large_video_day ON large_videos(day,source_day);
CREATE TABLE IF NOT EXISTS large_video_parts (
 video_id TEXT NOT NULL REFERENCES large_videos(id) ON DELETE CASCADE,
 idx INTEGER NOT NULL CHECK(idx>=0),
 bytes INTEGER NOT NULL CHECK(bytes>0),
 sha256 TEXT NOT NULL CHECK(length(sha256)=64),
 PRIMARY KEY(video_id,idx)
);
