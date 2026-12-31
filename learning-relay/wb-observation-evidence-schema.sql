-- Actual event-only game crop evidence; private, owner scoped and immutable.
CREATE TABLE IF NOT EXISTS wb_observation_evidence (
 owner TEXT NOT NULL, observation_id TEXT NOT NULL CHECK(length(observation_id)=64),
 role TEXT NOT NULL CHECK(role IN ('before','after','capture','ui')),
 crop_png TEXT NOT NULL CHECK(length(crop_png)<=87384),
 crop_sha256 TEXT NOT NULL CHECK(length(crop_sha256)=64),
 bytes INTEGER NOT NULL CHECK(bytes BETWEEN 1 AND 65536),
 width INTEGER NOT NULL CHECK(width BETWEEN 8 AND 768),
 height INTEGER NOT NULL CHECK(height BETWEEN 8 AND 768),
 received_ms INTEGER NOT NULL,
 PRIMARY KEY(owner,observation_id,role)
);
CREATE TABLE IF NOT EXISTS wb_observation_evidence_counts (
 owner TEXT PRIMARY KEY, used INTEGER NOT NULL CHECK(used>=0)
);
INSERT OR IGNORE INTO wb_observation_evidence_counts(owner,used)
 SELECT owner,COUNT(*) FROM wb_observation_evidence GROUP BY owner;
CREATE TRIGGER IF NOT EXISTS wb_observation_evidence_count_insert
 AFTER INSERT ON wb_observation_evidence
 BEGIN
 INSERT INTO wb_observation_evidence_counts(owner,used) VALUES(NEW.owner,1)
 ON CONFLICT(owner) DO UPDATE SET used=used+1;
 END;
CREATE TRIGGER IF NOT EXISTS wb_observation_evidence_count_delete
 AFTER DELETE ON wb_observation_evidence
 BEGIN UPDATE wb_observation_evidence_counts SET used=used-1 WHERE owner=OLD.owner; END;
