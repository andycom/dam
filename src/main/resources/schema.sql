-- DAM 原型数据库结构（幂等）
CREATE TABLE IF NOT EXISTS assets (
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    abs_path     TEXT UNIQUE NOT NULL,
    name         TEXT NOT NULL,
    folder       TEXT,                -- 所属库文件夹名
    type         TEXT NOT NULL,       -- img / vid
    size         INTEGER DEFAULT 0,
    mtime        INTEGER DEFAULT 0,
    taken_at     INTEGER DEFAULT 0,   -- 拍摄/文件时间（ms epoch）
    date_src     TEXT,                -- EXIF / 文件时间
    width        INTEGER DEFAULT 0,
    height       INTEGER DEFAULT 0,
    dur          REAL DEFAULT 0,      -- 视频时长(秒)
    fav          INTEGER DEFAULT 0,
    rating       INTEGER DEFAULT 0,
    pick         INTEGER DEFAULT 0,   -- 1 选片 / -1 拒绝 / 0 未标
    thumb_status TEXT DEFAULT 'pending', -- pending/done/fail
    created_at   INTEGER DEFAULT 0
);

CREATE TABLE IF NOT EXISTS tags (
    id   INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT UNIQUE NOT NULL
);

CREATE TABLE IF NOT EXISTS asset_tags (
    asset_id INTEGER NOT NULL,
    tag_id   INTEGER NOT NULL,
    PRIMARY KEY (asset_id, tag_id)
);

CREATE INDEX IF NOT EXISTS idx_assets_taken  ON assets(taken_at);
CREATE INDEX IF NOT EXISTS idx_assets_pick   ON assets(pick);
CREATE INDEX IF NOT EXISTS idx_assets_fav    ON assets(fav);
CREATE INDEX IF NOT EXISTS idx_assets_type   ON assets(type);
CREATE INDEX IF NOT EXISTS idx_assets_rating ON assets(rating);
