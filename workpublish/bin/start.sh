#!/bin/env bash

## 启动项目
echo "正在启动项目..."

# 设置工作目录
WORK_DIR="$(cd "$(dirname "$0")" && pwd)"

# 获取父目录（比如 /opt/app）
PARENT_DIR=$(dirname "$WORK_DIR")

# 创建日志目录
LOG_DIR_M="$PARENT_DIR/metaServer/logs"
LOG_DIR_D="$PARENT_DIR/dataServer/logs"
mkdir -p "$LOG_DIR_M"
mkdir -p "$LOG_DIR_D"

#echo "检查ZooKeeper是否运行..."
## 检查2181端口是否被占用（ZooKeeper默认端口）
#if ! nc -z localhost 2181; then
#    echo "ZooKeeper未运行，正在启动..."
#    # 在后台启动ZooKeeper
#    zkServer.sh start
#    echo "等待ZooKeeper启动..."
#    sleep 10  # 等待ZooKeeper完全启动
#else
#    echo "ZooKeeper已在运行"
#fi

# 启动3个metaServer
echo "启动3个metaServer..."
for i in {0..2}; do
    PORT=$((8000 + i))
    echo "启动metaServer on port $PORT..."
    nohup java -Dserver.port=$PORT -Dlog.path="$LOG_DIR_M" -jar "$WORK_DIR/../metaServer/metaServer-1.0.jar" > "$LOG_DIR_M/metaServer-$PORT.nohup.out" 2>&1&
done

# 启动4个dataServer
echo "启动4个dataServer..."
for i in {0..3}; do
    PORT=$((9000 + i))
    echo "启动dataServer on port $PORT..."
    nohup java -Dserver.port=$PORT -Dlog.path="$LOG_DIR_D" -jar "$WORK_DIR/../dataServer/dataServer-1.0.jar"  > "$LOG_DIR_D/dataServer-$PORT.nohup.out" 2>&1 &
done

echo "所有服务启动完成"
read -p "按回车键继续..."
