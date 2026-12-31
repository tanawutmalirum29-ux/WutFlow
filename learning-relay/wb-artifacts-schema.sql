-- Additive only. No API writes. An authorized curator provisions an immutable
-- signed/validated version and, separately, an explicitly approved latest pointer.
CREATE TABLE IF NOT EXISTS wb_artifacts (
 owner TEXT NOT NULL, kind TEXT NOT NULL CHECK(kind IN ('models','datasets')),
 profile TEXT NOT NULL,
 version TEXT NOT NULL CHECK(length(version) BETWEEN 1 AND 80 AND version<>'latest'),
 manifest_b64 TEXT NOT NULL CHECK(length(manifest_b64)<=349528),
 manifest_sha256 TEXT NOT NULL CHECK(length(manifest_sha256)=64),
 signature_b64 TEXT NOT NULL CHECK(length(signature_b64)<=10924),
 weights_b64 TEXT CHECK(length(weights_b64)<=349528),
 weights_sha256 TEXT CHECK(weights_sha256 IS NULL OR length(weights_sha256)=64),
 status TEXT NOT NULL CHECK(status IN ('candidate','approved','retired')),
 validated_ms INTEGER NOT NULL,
 PRIMARY KEY(owner,kind,profile,version)
);
CREATE TABLE IF NOT EXISTS wb_artifact_pointers (
 owner TEXT NOT NULL, kind TEXT NOT NULL CHECK(kind IN ('models','datasets')),
 profile TEXT NOT NULL,
 version TEXT NOT NULL,
 PRIMARY KEY(owner,kind,profile),
 FOREIGN KEY(owner,kind,profile,version) REFERENCES wb_artifacts(owner,kind,profile,version)
);
-- No mutation of approved artifact content. Retirement only, no reuse of ID.
CREATE TRIGGER IF NOT EXISTS wb_artifacts_immutable
BEFORE UPDATE OF manifest_b64,manifest_sha256,signature_b64,weights_b64,weights_sha256,version,owner,kind,profile
ON wb_artifacts
BEGIN SELECT RAISE(ABORT,'WB artifact immutable'); END;

CREATE TRIGGER IF NOT EXISTS wb_artifacts_no_reuse
BEFORE DELETE ON wb_artifacts
BEGIN SELECT RAISE(ABORT, 'WB artifact versions cannot be deleted; retire instead'); END;
