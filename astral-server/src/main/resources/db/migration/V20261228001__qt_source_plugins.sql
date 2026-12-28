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

-- Keep historic labels for audit rows, and retire the artifact-path selector.
UPDATE sys_dict_type SET status = 0 WHERE dict_code = 'qt_source_artifact_path';
UPDATE sys_dict_type SET dict_name = '插件装载结果', description = '已发布插件的匿名装载结果'
WHERE dict_code = 'qt_source_report_result';
UPDATE sys_dict_type SET dict_name = '插件发布状态', description = '音乐平台插件版本的投放状态'
WHERE dict_code = 'qt_source_release_state';
UPDATE sys_dict_data SET dict_label = '已撤销', description = '该版本已撤销，向受影响的客户端提供可用旧版本'
WHERE dict_value = 'bad' AND dict_type_id IN (SELECT id FROM sys_dict_type WHERE dict_code = 'qt_source_release_state');
INSERT INTO sys_dict_data (id, dict_type_id, dict_label, dict_value, dict_sort, status, description)
SELECT v.id, t.id, v.label, v.value, v.sort, 1, v.label
FROM sys_dict_type t
CROSS JOIN (VALUES (98201, '装载成功', 'success', 3), (98202, '装载失败', 'failed', 4)) v(id, label, value, sort)
WHERE t.dict_code = 'qt_source_report_result'
AND NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type_id = t.id AND d.dict_value = v.value);
