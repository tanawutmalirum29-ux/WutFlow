-- Additive migration, existing DB, no new paid service or deletion.
CREATE TABLE IF NOT EXISTS wb_shapes (
 owner TEXT NOT NULL, id TEXT NOT NULL CHECK(length(id)=64),
 profile TEXT NOT NULL, mask TEXT NOT NULL,
 crop_png TEXT NOT NULL CHECK(length(crop_png)<=65536),
 crop_sha256 TEXT NOT NULL CHECK(length(crop_sha256)=64),
 bytes INTEGER NOT NULL CHECK(bytes BETWEEN 1 AND 49152),
 confirmed_ms INTEGER NOT NULL,
 PRIMARY KEY(owner,id)
);
