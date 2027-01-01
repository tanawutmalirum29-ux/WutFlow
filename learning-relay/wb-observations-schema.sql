-- Real-play candidate records only, never a verified rule profile.
CREATE TABLE IF NOT EXISTS wb_observations (
 owner TEXT NOT NULL,
 id TEXT NOT NULL CHECK(length(id)=64),
 kind TEXT NOT NULL CHECK(kind IN ('batch','transition','game_over','discrepancy')),
 profile TEXT NOT NULL,
 payload TEXT NOT NULL CHECK(length(payload)<=4096),
 received_ms INTEGER NOT NULL,
 PRIMARY KEY(owner,id)
);
CREATE INDEX IF NOT EXISTS wb_observations_owner_kind ON wb_observations(owner,kind,id);

-- O(1) owner quota lookup avoids scanning thousands of rows on every insert.
CREATE TABLE IF NOT EXISTS wb_observation_counts (owner TEXT PRIMARY KEY, used INTEGER NOT NULL CHECK(used>=0));
INSERT OR IGNORE INTO wb_observation_counts(owner,used) SELECT owner,COUNT(*) FROM wb_observations GROUP BY owner;
CREATE TRIGGER IF NOT EXISTS wb_observation_count_insert AFTER INSERT ON wb_observations
BEGIN
 INSERT INTO wb_observation_counts(owner,used) VALUES(NEW.owner,1)
 ON CONFLICT(owner) DO UPDATE SET used=used+1;
END;
CREATE TRIGGER IF NOT EXISTS wb_observation_count_delete AFTER DELETE ON wb_observations
BEGIN
 UPDATE wb_observation_counts SET used=used-1 WHERE owner=OLD.owner;
END;
