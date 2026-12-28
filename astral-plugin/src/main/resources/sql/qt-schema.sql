-- ============================================
-- 轻听(App) API 插件表结构（自动创建）
-- H2 / MySQL 兼容：创建 qt_* 表，实体主键由全局序列(astral_id)生成，故不设自增
-- 说明：轻听 App 用户已并入宿主 sys_user（user_type='APP'），鉴权统一走 Sa-Token，
--       故不再单独建 qt_user / qt_user_token 表。
-- ============================================

CREATE TABLE IF NOT EXISTS qt_app_update (
    id BIGINT PRIMARY KEY,
    version_code BIGINT NOT NULL,
    platforms VARCHAR(64) NOT NULL DEFAULT '',
    version_name VARCHAR(64),
    -- 发版公告支持 HTML 富文本，512 装不下（V20261018001 已把存量库加宽到 5000）
    version_info VARCHAR(5000),
    update_type VARCHAR(32),
    download_url VARCHAR(1024),
    channel VARCHAR(16) NOT NULL DEFAULT 'stable',
    download_mode VARCHAR(16) NOT NULL DEFAULT 'app',
    browser_url VARCHAR(512),
    is_github BIGINT NOT NULL DEFAULT 0,
    is_force SMALLINT NOT NULL DEFAULT 0,
    is_published SMALLINT NOT NULL DEFAULT 0,
    file_size BIGINT,
    md5 VARCHAR(64),
    create_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_qt_update_version ON qt_app_update(version_code, channel);

-- 已有表（旧结构）补列：幂等，兼容已存在的数据表
ALTER TABLE qt_app_update ADD COLUMN IF NOT EXISTS channel VARCHAR(16) NOT NULL DEFAULT 'stable';
ALTER TABLE qt_app_update ADD COLUMN IF NOT EXISTS download_mode VARCHAR(16) NOT NULL DEFAULT 'app';
-- 版本更新「一版本多平台」（与 sys_notice.channel 同款方案）：
-- 一行承载多个平台，platforms 是逗号分隔的平台号（如 '1101,1106'），匹配在 Java 侧精确拆分，
-- 不用 SQL LIKE（平台号互为子串会误命中）。旧单值 type 列已由 Flyway V20261011001 迁移并删除，
-- 这里不再补 type 列；全新库由上面的 CREATE 直接建 platforms。
ALTER TABLE qt_app_update ADD COLUMN IF NOT EXISTS platforms VARCHAR(64) NOT NULL DEFAULT '';
-- 版本更新下载改造(UPDATE_DESIGN.md)：双链接 + GitHub 加速
ALTER TABLE qt_app_update ADD COLUMN IF NOT EXISTS browser_url VARCHAR(512);
ALTER TABLE qt_app_update ADD COLUMN IF NOT EXISTS is_github BIGINT NOT NULL DEFAULT 0;
ALTER TABLE qt_app_update ADD COLUMN IF NOT EXISTS is_force SMALLINT NOT NULL DEFAULT 0;
ALTER TABLE qt_app_update ADD COLUMN IF NOT EXISTS is_published SMALLINT NOT NULL DEFAULT 0;
ALTER TABLE qt_app_update ADD COLUMN IF NOT EXISTS file_size BIGINT;
ALTER TABLE qt_app_update ADD COLUMN IF NOT EXISTS md5 VARCHAR(64);

-- 版本更新「一版本多产物」（UPDATE_ARTIFACT_DESIGN.md）：
-- 一个版本（platforms + version_code）可对应多个安装包（Windows 三架构 x64/x86/arm64、
-- macOS x86_64/aarch64、Linux deb 与 AppImage 等）。产物明细下沉到子表，
-- 主表 download_url/browser_url/file_size/md5 保留为「单产物时代的兜底值」，
-- 客户端按自身 platform + arch 命中子表对应行；命中不到时回退主表（兼容旧版本数据）。
CREATE TABLE IF NOT EXISTS qt_app_update_artifact (
    id BIGINT PRIMARY KEY,
    update_id BIGINT NOT NULL,
    platform BIGINT,
    arch VARCHAR(16),
    download_url VARCHAR(1024),
    browser_url VARCHAR(512),
    is_github BIGINT NOT NULL DEFAULT 0,
    file_size BIGINT,
    md5 VARCHAR(64),
    sort BIGINT NOT NULL DEFAULT 0,
    create_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_qt_update_artifact ON qt_app_update_artifact(update_id, platform);

-- GitHub 加速前缀配置表（UPDATE_DESIGN.md §1.2，多行，探测顺序按 sort 升序）
CREATE TABLE IF NOT EXISTS qt_github_accel (
    id          BIGINT PRIMARY KEY,
    name        VARCHAR(64),
    prefix_url  VARCHAR(256) NOT NULL,
    is_show     BIGINT NOT NULL DEFAULT 1,
    sort        BIGINT NOT NULL DEFAULT 0,
    remark      VARCHAR(255),
    create_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS qt_user_daka (
    id BIGINT PRIMARY KEY,
    uid BIGINT NOT NULL,
    data DATE NOT NULL,
    integral BIGINT NOT NULL DEFAULT 0,
    is_use_code BIGINT NOT NULL DEFAULT 0,
    create_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
-- 同一用户同一天只能签到一次：唯一约束是幂等性的最终保证（应用层「先查后插」有并发窗口）
CREATE UNIQUE INDEX IF NOT EXISTS uk_qt_daka_uid_data ON qt_user_daka(uid, data);
CREATE TABLE IF NOT EXISTS qt_like_playlist (
    id BIGINT PRIMARY KEY,
    uid BIGINT NOT NULL,
    pid VARCHAR(64) NOT NULL,
    platform VARCHAR(16) NOT NULL,
    pic_url VARCHAR(256),
    name VARCHAR(128),
    is_import SMALLINT NOT NULL DEFAULT 0,
    deleted_at TIMESTAMP,
    updated_seq BIGINT,
    updated_at TIMESTAMP,
    create_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_qt_like_playlist ON qt_like_playlist(uid, deleted_at);
-- 收藏同步(LIKE_SYNC_DESIGN.md)：用户维度 seq 游标索引
ALTER TABLE qt_like_playlist ADD COLUMN IF NOT EXISTS updated_seq BIGINT;
ALTER TABLE qt_like_playlist ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP;
CREATE INDEX IF NOT EXISTS idx_like_playlist_uid_seq ON qt_like_playlist(uid, updated_seq);
-- 历史重复数据去重（旧全量同步并发/重试产生重复行）：同 uid+pid+platform 保留1条（未删除优先、更新时间新者优先）
DELETE FROM qt_like_playlist WHERE id IN (
    SELECT id FROM (
        SELECT id, ROW_NUMBER() OVER (PARTITION BY uid, pid, platform ORDER BY (deleted_at IS NULL) DESC, update_time DESC, id DESC) AS rn
        FROM qt_like_playlist
    ) t WHERE t.rn > 1
);
-- 全量唯一索引：支撑收藏 upsert（ON CONFLICT 命中软删行并复活，幂等防重）
CREATE UNIQUE INDEX IF NOT EXISTS uk_like_playlist_key ON qt_like_playlist(uid, pid, platform);

CREATE TABLE IF NOT EXISTS qt_like_song (
    id BIGINT PRIMARY KEY,
    uid BIGINT NOT NULL,
    sid VARCHAR(64) NOT NULL,
    pid VARCHAR(64),
    platform VARCHAR(16) NOT NULL,
    name VARCHAR(128),
    singer VARCHAR(128),
    album VARCHAR(128),
    hash VARCHAR(128),
    pic_url VARCHAR(2048),
    deleted_at TIMESTAMP,
    updated_seq BIGINT,
    updated_at TIMESTAMP,
    create_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_qt_like_song ON qt_like_song(uid, sid, platform, deleted_at);
-- 收藏同步(LIKE_SYNC_DESIGN.md)：用户维度 seq 游标索引
ALTER TABLE qt_like_song ADD COLUMN IF NOT EXISTS updated_seq BIGINT;
ALTER TABLE qt_like_song ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP;
-- 收藏歌曲封面入库与多端同步(LIKE_SONG_PIC_SYNC_DESIGN.md)：封面 URL 快照，可空
ALTER TABLE qt_like_song ADD COLUMN IF NOT EXISTS pic_url VARCHAR(2048);
CREATE INDEX IF NOT EXISTS idx_like_song_uid_seq ON qt_like_song(uid, updated_seq);
-- 历史重复数据去重（旧全量同步并发/重试产生重复行）：同 uid+sid+platform+pid 保留1条（未删除优先、更新时间新者优先）
DELETE FROM qt_like_song WHERE id IN (
    SELECT id FROM (
        SELECT id, ROW_NUMBER() OVER (PARTITION BY uid, sid, platform, pid ORDER BY (deleted_at IS NULL) DESC, update_time DESC, id DESC) AS rn
        FROM qt_like_song
    ) t WHERE t.rn > 1
);
-- 全量唯一索引：支撑收藏 upsert（ON CONFLICT 命中软删行并复活，幂等防重）
CREATE UNIQUE INDEX IF NOT EXISTS uk_like_song_key ON qt_like_song(uid, sid, platform);
-- 歌单维度收藏（LIKE_SYNC_DESIGN §2.1 pid）：同一歌曲可同时收藏到多个歌单（每歌单一行）。
-- 迁移：历史 NULL pid 归一为 ''（不归属具体歌单），再以 (uid,sid,platform,pid) 重建唯一索引。
UPDATE qt_like_song SET pid = '' WHERE pid IS NULL;
ALTER TABLE qt_like_song ALTER COLUMN pid SET DEFAULT '';
DROP INDEX IF EXISTS uk_like_song_key;
CREATE UNIQUE INDEX IF NOT EXISTS uk_like_song_key_pid ON qt_like_song(uid, sid, platform, pid);

-- 字段注释（幂等，启动可重复执行）
COMMENT ON COLUMN qt_app_update.id IS '主键ID';
COMMENT ON COLUMN qt_app_update.version_code IS '版本号';
COMMENT ON COLUMN qt_app_update.platforms IS '适用平台(逗号分隔,1101安卓/1102iOS/1103Windows/1104Linux/1105macOS/1106鸿蒙)';
COMMENT ON COLUMN qt_app_update.version_name IS '版本名称';
COMMENT ON COLUMN qt_app_update.version_info IS '版本信息';
COMMENT ON COLUMN qt_app_update.update_type IS '更新提示方式(1-弹窗 2-红点 3-无提示)';
COMMENT ON COLUMN qt_app_update.download_url IS '直链下载地址(GitHub时填原始release链接;历史&&多链接已废弃)';
COMMENT ON COLUMN qt_app_update.browser_url IS '浏览器下载地址(可空,双链接之一)';
COMMENT ON COLUMN qt_app_update.is_github IS '直链是否为GitHub链接(1-是参与加速拼接 0-否)';
COMMENT ON COLUMN qt_app_update.download_mode IS '下载方式(已废弃保留:新逻辑按双链接并存,不再按模式二选一)';
COMMENT ON COLUMN qt_app_update.is_published IS '是否发布(1-已发布App端收到更新通知 0-未发布仅本地测试不推送不校验非官方)';
COMMENT ON COLUMN qt_app_update.create_time IS '创建时间';
COMMENT ON COLUMN qt_app_update.update_time IS '更新时间';
COMMENT ON COLUMN qt_user_daka.id IS '主键ID';
COMMENT ON COLUMN qt_app_update_artifact.id IS '主键ID';
COMMENT ON COLUMN qt_app_update_artifact.update_id IS '所属版本ID（qt_app_update.id）';
COMMENT ON COLUMN qt_app_update_artifact.platform IS '平台（1101-Android 1102-iOS 1103-Windows 1104-Linux 1105-macOS 1106-HarmonyOS；空=不限）';
COMMENT ON COLUMN qt_app_update_artifact.arch IS 'CPU架构（x64/x86/arm64/arm64ec/ppc64le 等，大小写不敏感；空=不限）';
COMMENT ON COLUMN qt_app_update_artifact.download_url IS '直链下载地址';
COMMENT ON COLUMN qt_app_update_artifact.browser_url IS '浏览器下载地址（可空，桌面端兜底）';
COMMENT ON COLUMN qt_app_update_artifact.is_github IS '直链是否为GitHub链接（1-是参与加速拼接 0-否）';
COMMENT ON COLUMN qt_app_update_artifact.file_size IS '安装包大小（字节）';
COMMENT ON COLUMN qt_app_update_artifact.md5 IS '安装包MD5';
COMMENT ON COLUMN qt_app_update_artifact.sort IS '排序（小的在前，用于同平台兜底取第一条）';
COMMENT ON COLUMN qt_app_update_artifact.create_time IS '创建时间';
COMMENT ON COLUMN qt_app_update_artifact.update_time IS '更新时间';
COMMENT ON COLUMN qt_user_daka.uid IS '用户ID';
COMMENT ON COLUMN qt_user_daka.data IS '打卡日期';
COMMENT ON COLUMN qt_user_daka.integral IS '积分';
COMMENT ON COLUMN qt_user_daka.is_use_code IS '是否使用打卡码(0-否 1-是)';
COMMENT ON COLUMN qt_user_daka.create_time IS '创建时间';
COMMENT ON COLUMN qt_user_daka.update_time IS '更新时间';
COMMENT ON COLUMN qt_like_playlist.id IS '主键ID';
COMMENT ON COLUMN qt_like_playlist.uid IS '用户ID';
COMMENT ON COLUMN qt_like_playlist.pid IS '歌单ID';
COMMENT ON COLUMN qt_like_playlist.platform IS '平台(1-网易云 2-QQ音乐 3-酷狗 4-酷我 5-其他)';
COMMENT ON COLUMN qt_like_playlist.pic_url IS '封面图';
COMMENT ON COLUMN qt_like_playlist.name IS '歌单名称';
COMMENT ON COLUMN qt_like_playlist.is_import IS '是否导入(0-否 1-是)';
COMMENT ON COLUMN qt_like_playlist.deleted_at IS '删除时间';
COMMENT ON COLUMN qt_like_playlist.updated_seq IS '用户收藏变更序号(多端同步游标,用户维度递增)';
COMMENT ON COLUMN qt_like_playlist.updated_at IS '收藏状态变更时间';
COMMENT ON COLUMN qt_like_playlist.create_time IS '创建时间';
COMMENT ON COLUMN qt_like_playlist.update_time IS '更新时间';
COMMENT ON COLUMN qt_like_song.id IS '主键ID';
COMMENT ON COLUMN qt_like_song.uid IS '用户ID';
COMMENT ON COLUMN qt_like_song.sid IS '歌曲ID';
COMMENT ON COLUMN qt_like_song.pid IS '歌曲所属歌单ID(空串=不归属具体歌单,同一歌曲可收藏到多个歌单)';
COMMENT ON COLUMN qt_like_song.platform IS '平台(1-网易云 2-QQ音乐 3-酷狗 4-酷我 5-其他)';
COMMENT ON COLUMN qt_like_song.name IS '歌曲名';
COMMENT ON COLUMN qt_like_song.singer IS '歌手';
COMMENT ON COLUMN qt_like_song.album IS '专辑';
COMMENT ON COLUMN qt_like_song.hash IS '歌曲Hash';
COMMENT ON COLUMN qt_like_song.pic_url IS '歌曲封面图片地址(URL快照,可空)';
COMMENT ON COLUMN qt_like_song.deleted_at IS '删除时间';
COMMENT ON COLUMN qt_like_song.updated_seq IS '用户收藏变更序号(多端同步游标,用户维度递增)';
COMMENT ON COLUMN qt_like_song.updated_at IS '收藏状态变更时间';
COMMENT ON COLUMN qt_like_song.create_time IS '创建时间';
COMMENT ON COLUMN qt_like_song.update_time IS '更新时间';
COMMENT ON COLUMN qt_github_accel.id IS '主键ID';
COMMENT ON COLUMN qt_github_accel.name IS '节点名称(如ghfast)';
COMMENT ON COLUMN qt_github_accel.prefix_url IS '加速前缀(最终地址=前缀+原始链接直接拼接)';
COMMENT ON COLUMN qt_github_accel.is_show IS '是否启用(1-启用参与App端探测 0-停用)';
COMMENT ON COLUMN qt_github_accel.sort IS '排序(探测顺序,小在前)';
COMMENT ON COLUMN qt_github_accel.remark IS '备注';
COMMENT ON COLUMN qt_github_accel.create_time IS '创建时间';
COMMENT ON COLUMN qt_github_accel.update_time IS '更新时间';

-- ============================================================================
-- 每个平台插件独立发布。历史记录的 plugin_id 保持为空，不再参与目录投递。
-- app_version_codes / artifacts 用 TEXT 存 JSON 而不是 jsonb：两列都不参与 SQL 过滤，
-- 用 TEXT 可避开 PG jsonb 与 JDBC/MyBatis 的类型处理坑，序列化统一在服务层用 Jackson 做。
-- ============================================================================

CREATE TABLE IF NOT EXISTS qt_source_release (
    id                  BIGINT PRIMARY KEY,
    plugin_id           VARCHAR(80),
    source_version_code BIGINT NOT NULL,
    source_version_name VARCHAR(64),
    platforms           VARCHAR(64) NOT NULL,
    host_api_version    BIGINT NOT NULL DEFAULT 2,
    app_version_codes   TEXT NOT NULL DEFAULT '',
    channel             VARCHAR(16) NOT NULL DEFAULT 'stable',
    notes               VARCHAR(1024),
    artifacts           TEXT NOT NULL DEFAULT '',
    rollback_to         BIGINT,
    is_bad              SMALLINT NOT NULL DEFAULT 0,
    is_published        SMALLINT NOT NULL DEFAULT 0,
    published_at        TIMESTAMP,
    create_time         TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time         TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 已建库的幂等补列（新建表时上面已含该列）
ALTER TABLE qt_source_release ADD COLUMN IF NOT EXISTS published_at TIMESTAMP;

ALTER TABLE qt_source_release ADD COLUMN IF NOT EXISTS plugin_id VARCHAR(80);
ALTER TABLE qt_source_release ALTER COLUMN host_api_version SET DEFAULT 2;
CREATE UNIQUE INDEX IF NOT EXISTS uk_qt_plugin_release_code
    ON qt_source_release (plugin_id, source_version_code, channel);
DROP INDEX IF EXISTS uk_qt_source_release_code;

CREATE INDEX IF NOT EXISTS idx_qt_source_release_lookup
    ON qt_source_release (channel, is_published, source_version_code DESC);

CREATE TABLE IF NOT EXISTS qt_source_report (
    id                  BIGINT PRIMARY KEY,
    plugin_id           VARCHAR(80),
    platform            BIGINT NOT NULL DEFAULT 0,
    app_version_code    BIGINT NOT NULL DEFAULT 0,
    source_version_code BIGINT NOT NULL DEFAULT 0,
    result              VARCHAR(32) NOT NULL DEFAULT '',
    detail              VARCHAR(1024),
    create_time         TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time         TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE qt_source_report ADD COLUMN IF NOT EXISTS plugin_id VARCHAR(80);
CREATE INDEX IF NOT EXISTS idx_qt_plugin_report_lookup
    ON qt_source_report (plugin_id, source_version_code, result);
DROP INDEX IF EXISTS idx_qt_source_report_lookup;

COMMENT ON TABLE qt_source_release IS '音乐平台插件发布记录';
COMMENT ON COLUMN qt_source_release.plugin_id IS '官方插件标识（历史记录为空）';
COMMENT ON COLUMN qt_source_release.id IS '主键ID';
COMMENT ON COLUMN qt_source_release.source_version_code IS '独立插件版本号（与签名文件一致）';
COMMENT ON COLUMN qt_source_release.source_version_name IS '插件展示版本';
COMMENT ON COLUMN qt_source_release.platforms IS '适用系统编号（1101 至 1106，逗号分隔）';
COMMENT ON COLUMN qt_source_release.host_api_version IS '宿主协议版本';
COMMENT ON COLUMN qt_source_release.app_version_codes IS '按平台准入的应用版本号(JSON,如{"1103":[102],"1101":[304]},平台缺省或空数组=不限制)';
COMMENT ON COLUMN qt_source_release.channel IS '发布渠道（stable 或 beta）';
COMMENT ON COLUMN qt_source_release.notes IS '更新说明(客户端设置页展示)';
COMMENT ON COLUMN qt_source_release.artifacts IS '单个插件的已验签目录条目（JSON）';
COMMENT ON COLUMN qt_source_release.rollback_to IS '指定回退到的版本号(可空)';
COMMENT ON COLUMN qt_source_release.is_bad IS '已撤销的插件版本';
COMMENT ON COLUMN qt_source_release.is_published IS '是否发布(1-已发布,客户端可拉到)';
COMMENT ON COLUMN qt_source_release.published_at IS '首次发布时间';
COMMENT ON COLUMN qt_source_release.create_time IS '创建时间';
COMMENT ON COLUMN qt_source_release.update_time IS '更新时间';
COMMENT ON TABLE qt_source_report IS '音乐平台插件装载统计';
COMMENT ON COLUMN qt_source_report.plugin_id IS '官方插件标识（历史记录为空）';
COMMENT ON COLUMN qt_source_report.id IS '主键ID';
COMMENT ON COLUMN qt_source_report.platform IS '客户端系统编号（1101 至 1106）';
COMMENT ON COLUMN qt_source_report.app_version_code IS '客户端应用版本号';
COMMENT ON COLUMN qt_source_report.source_version_code IS '插件版本号';
COMMENT ON COLUMN qt_source_report.result IS '装载结果（success 或 failed）';
COMMENT ON COLUMN qt_source_report.detail IS '装载阶段（loaded 或 load_error）';
COMMENT ON COLUMN qt_source_report.create_time IS '创建时间';
COMMENT ON COLUMN qt_source_report.update_time IS '更新时间';

CREATE TABLE IF NOT EXISTS qt_plugin_routes (
    uid BIGINT PRIMARY KEY,
    revision BIGINT NOT NULL CHECK (revision > 0),
    routes TEXT NOT NULL,
    update_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE qt_plugin_routes IS '用户主动同步的官方插件线路和数据偏好';
