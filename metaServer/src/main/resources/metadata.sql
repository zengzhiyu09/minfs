--文件节点表： 文件绝对路径 文件类型 文件大小 文件修改时间
CREATE TABLE IF NOT EXISTS inodes (
    path TEXT NOT NULL PRIMARY KEY,
    type INTEGER NOT NULL,
    size BIGINT NULL,
    mtime BIGINT NULL
);
--副本文件块表： id 对应存储的文件的路径 在ds中的节点
CREATE TABLE IF NOT EXISTS blocks (
    block_id TEXT NOT NULL,
    file_path TEXT NOT NULL,
    ds_node TEXT NOT NULL,
    PRIMARY KEY ("block_id", "ds_node")
);