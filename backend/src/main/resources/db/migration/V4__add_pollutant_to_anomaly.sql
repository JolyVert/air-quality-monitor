-- detection runs for PM2.5 and PM10, so one sensor can have two anomalies at the same time
ALTER TABLE anomaly ADD COLUMN pollutant VARCHAR(8) NOT NULL DEFAULT 'PM25';
ALTER TABLE anomaly ALTER COLUMN pollutant DROP DEFAULT;
ALTER TABLE anomaly RENAME COLUMN pm25 TO concentration;
ALTER TABLE anomaly RENAME COLUMN background_pm25 TO background;
ALTER TABLE anomaly DROP CONSTRAINT anomaly_pkey;
ALTER TABLE anomaly ADD PRIMARY KEY (sensor_id, detected_at, pollutant);
