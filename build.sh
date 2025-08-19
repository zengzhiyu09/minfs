#!/bin/env bash

## 实现一键编译整个项目
mvn -Dmaven.test.skip=true -U clean package


## 检查编译是否成功
if [ $? -eq 0 ]; then
    echo "项目编译成功"

    WORKPUBLISH_DIR="workpublish"
 ## 查找各个模块生成的jar文件并复制到对应目录
    echo "查找并复制jar文件..."

    # 查找metaServer模块的jar文件
    if [ -d "metaServer/target" ]; then
        META_JAR=$(find metaServer/target -name "*.jar" -type f -not -name "*sources*" -not -name "*javadoc*" | head -n 1)
        if [ -n "$META_JAR" ] && [ -f "$META_JAR" ]; then
            echo "找到metaServer jar文件: $META_JAR"
            cp "$META_JAR" "$WORKPUBLISH_DIR/metaServer/"
            echo "已将metaServer jar文件复制到 $WORKPUBLISH_DIR/metaServer/"
        else
            echo "未找到metaServer的jar文件"
        fi
    else
        echo "metaServer模块的target目录不存在"
    fi

    # 查找dataServer模块的jar文件
    if [ -d "dataServer/target" ]; then
        DATA_JAR=$(find dataServer/target -name "*.jar" -type f -not -name "*sources*" -not -name "*javadoc*" | head -n 1)
        if [ -n "$DATA_JAR" ] && [ -f "$DATA_JAR" ]; then
            echo "找到dataServer jar文件: $DATA_JAR"
            cp "$DATA_JAR" "$WORKPUBLISH_DIR/dataServer/"
            echo "已将dataServer jar文件复制到 $WORKPUBLISH_DIR/dataServer/"
        else
            echo "未找到dataServer的jar文件"
        fi
    else
        echo "dataServer模块的target目录不存在"
    fi

    # 查找easyClient模块的jar文件
    if [ -d "easyClient/target" ]; then
        CLIENT_JAR=$(find easyClient/target -name "*.jar" -type f -not -name "*sources*" -not -name "*javadoc*" | head -n 1)
        if [ -n "$CLIENT_JAR" ] && [ -f "$CLIENT_JAR" ]; then
            echo "找到easyClient jar文件: $CLIENT_JAR"
            cp "$CLIENT_JAR" "$WORKPUBLISH_DIR/easyClient/"
            echo "已将easyClient jar文件复制到 $WORKPUBLISH_DIR/easyClient/"
        else
            echo "未找到easyClient的jar文件"
        fi
    else
        echo "easyClient模块的target目录不存在"
    fi

    # 创建数据库目录并初始化数据库
    echo "初始化SQLite数据库..."
    DB_DIR="D:/data/minfs/metaserver"
    mkdir -p "$DB_DIR"

    # 检查 sqlite3 命令是否可用
    if command -v sqlite3 &> /dev/null; then
        # 为每个可能的metaServer实例创建数据库文件
        for port in 8000 8001 8002; do
            DB_FILE="$DB_DIR/metaserver_$port.db"
            if [ ! -f "$DB_FILE" ]; then
                echo "创建数据库文件: $DB_FILE"
                sqlite3 "$DB_FILE" < "metaServer/src/main/resources/metadata.sql"
                if [ $? -eq 0 ]; then
                    echo "成功初始化数据库: $DB_FILE"
                else
                    echo "初始化数据库失败: $DB_FILE"
                fi
            else
                echo "数据库文件已存在: $DB_FILE"
            fi
        done

        # 创建默认数据库文件
        DEFAULT_DB="$DB_DIR/metaserver.db"
        if [ ! -f "$DEFAULT_DB" ]; then
            echo "创建默认数据库文件: $DEFAULT_DB"
            sqlite3 "$DEFAULT_DB" < "metaServer/src/main/resources/metadata.sql"
            if [ $? -eq 0 ]; then
                echo "成功初始化默认数据库: $DEFAULT_DB"
            else
                echo "初始化默认数据库失败: $DEFAULT_DB"
            fi
        else
            echo "默认数据库文件已存在: $DEFAULT_DB"
        fi
    else
        echo "警告: 未找到 sqlite3 命令，跳过数据库初始化"
        echo "请安装 sqlite3 工具以自动初始化数据库"
    fi
         # 赋予start.sh执行权限
        chmod +x "$WORKPUBLISH_DIR/bin/start.sh"

        echo "项目已打包到 $WORKPUBLISH_DIR 目录"

else
    echo "项目编译失败"
    read -p "按回车键继续..."
    exit 1
fi
read -p "按回车键继续..."