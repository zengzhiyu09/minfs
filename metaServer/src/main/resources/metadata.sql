--命名空间表：id 空间名
DROP TABLE IF EXISTS filesystems;
CREATE TABLE filesystems (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name VARCHAR(50) UNIQUE NOT NULL
);
--文件节点表： 文件绝对路径 文件类型 文件大小 文件修改时间 所属文件系统名 文件uuid
DROP TABLE IF EXISTS inodes;
CREATE TABLE inodes (
    path TEXT NOT NULL,
    type INTEGER NOT NULL,
    size BIGINT NOT NULL,
    mtime BIGINT NULL,
    file_system VARCHAR(50) NOT NULL,
    file_uuid TEXT NULL,
    PRIMARY KEY (path, file_system)
);
--副本文件块表： 块id（全局唯一） 对应存储的文件的路径 在ds中的节点 所属文件系统名
DROP TABLE IF EXISTS blocks;
CREATE TABLE blocks (
    block_id TEXT NOT NULL,
    file_path TEXT NOT NULL,
    ds_node TEXT NOT NULL,
    file_system VARCHAR(50) NOT NULL,
    PRIMARY KEY (block_id, ds_node)
);