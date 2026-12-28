-- QtSchemaInitializer creates missing tables after Flyway on a fresh installation.
DO $migration$
BEGIN
    IF to_regclass('qt_source_release') IS NOT NULL THEN
        ALTER TABLE qt_source_release ADD COLUMN IF NOT EXISTS plugin_id VARCHAR(80);
        ALTER TABLE qt_source_release ALTER COLUMN host_api_version SET DEFAULT 2;
        CREATE UNIQUE INDEX IF NOT EXISTS uk_qt_plugin_release_code
            ON qt_source_release (plugin_id, source_version_code, channel);
        DROP INDEX IF EXISTS uk_qt_source_release_code;
    END IF;
    IF to_regclass('qt_source_report') IS NOT NULL THEN
        ALTER TABLE qt_source_report ADD COLUMN IF NOT EXISTS plugin_id VARCHAR(80);
        CREATE INDEX IF NOT EXISTS idx_qt_plugin_report_lookup
            ON qt_source_report (plugin_id, source_version_code, result);
        DROP INDEX IF EXISTS idx_qt_source_report_lookup;
    END IF;
END
$migration$;
