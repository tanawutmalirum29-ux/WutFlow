-- Real-play candidate records only, never a verified rule profile.
CREATE TABLE IF NOT EXISTS wb_observations (
 owner TEXT NOT NULL,
 id TEXT NOT NULL CHECK(length(id)=64),
 kind TEXT NOT NULL CHECK(kind IN ('batch','transition','game_over')),
 profile TEXT NOT NULL,
 payload TEXT NOT NULL CHECK(length(payload)<=4096),
 received_ms INTEGER NOT NULL,
 PRIMARY KEY(owner,id)
);
CREATE INDEX IF NOT EXISTS wb_observations_owner_kind ON wb_observations(owner,kind,id);
