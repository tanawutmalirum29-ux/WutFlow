CREATE TABLE IF NOT EXISTS samples (
  id TEXT PRIMARY KEY CHECK(length(id)=64),
  day TEXT NOT NULL,
  device_day TEXT NOT NULL,
  arrived INTEGER NOT NULL,
  payload TEXT,
  delivered INTEGER
);
CREATE INDEX IF NOT EXISTS samples_day ON samples(day);
CREATE INDEX IF NOT EXISTS samples_device_day ON samples(day, device_day);
CREATE INDEX IF NOT EXISTS samples_pending ON samples(arrived) WHERE delivered IS NULL;
