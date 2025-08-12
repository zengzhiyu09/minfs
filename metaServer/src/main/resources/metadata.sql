
CREATE TABLE IF NOT EXISTS inodes (
    path TEXT NOT NULL PRIMARY KEY,
    type INTEGER NOT NULL,
    size BIGINT NULL,
    mtime BIGINT NULL
);

CREATE TABLE IF NOT EXISTS blocks (
    block_id TEXT NOT NULL,
    file_path TEXT NOT NULL,
    ds_node TEXT NOT NULL,
    PRIMARY KEY ("block_id", "ds_node")
);