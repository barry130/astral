CREATE TABLE IF NOT EXISTS qt_plugin_routes (
    uid BIGINT PRIMARY KEY,
    revision BIGINT NOT NULL CHECK (revision > 0),
    routes TEXT NOT NULL,
    update_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
