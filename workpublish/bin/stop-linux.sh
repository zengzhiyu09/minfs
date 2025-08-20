#!/bin/bash

## 停止项目 (Linux版本)
echo "正在停止项目 (Linux)..."

# 设置工作目录
WORK_DIR="$(cd "$(dirname "$0")" && pwd)"

# 停止所有 metaServer 进程
echo "停止metaServer进程..."
for PORT in 8000 8001 8002; do
    echo "正在停止运行在端口 $PORT 的metaServer..."

    # Linux 系统使用 lsof 获取 PID
    if command -v lsof &> /dev/null; then
        PIDS=$(lsof -ti:$PORT 2>/dev/null)
        if [ -n "$PIDS" ]; then
            for PID in $PIDS; do
                kill -9 $PID 2>/dev/null
                if [ $? -eq 0 ]; then
                    echo "已停止metaServer进程 (PID: $PID, PORT: $PORT)"
                else
                    echo "停止metaServer进程失败 (PID: $PID, PORT: $PORT)"
                fi
            done
        else
            echo "未找到运行在端口 $PORT 的metaServer进程"
        fi
    else
        echo "lsof 命令不可用，跳过端口 $PORT 的进程查找"
    fi
done

# 停止所有 dataServer 进程
echo "停止dataServer进程..."
for PORT in 9000 9001 9002 9003; do
    echo "正在停止运行在端口 $PORT 的dataServer..."

    # Linux 系统使用 lsof 获取 PID
    if command -v lsof &> /dev/null; then
        PIDS=$(lsof -ti:$PORT 2>/dev/null)
        if [ -n "$PIDS" ]; then
            for PID in $PIDS; do
                kill -9 $PID 2>/dev/null
                if [ $? -eq 0 ]; then
                    echo "已停止dataServer进程 (PID: $PID, PORT: $PORT)"
                else
                    echo "停止dataServer进程失败 (PID: $PID, PORT: $PORT)"
                fi
            done
        else
            echo "未找到运行在端口 $PORT 的dataServer进程"
        fi
    else
        echo "lsof 命令不可用，跳过端口 $PORT 的进程查找"
    fi
done

# 使用 jps 的备用方法
#echo "检查是否有残留的Java进程..."
#
#if command -v jps &> /dev/null; then
#    # 查找metaServer相关进程
#    META_PIDS=$(jps -v | grep -i metaServer | awk '{print $1}')
#    if [ -n "$META_PIDS" ]; then
#        echo "发现残留的metaServer进程，PID: $META_PIDS"
#        for PID in $META_PIDS; do
#            kill -9 $PID 2>/dev/null
#            if [ $? -eq 0 ]; then
#                echo "已停止metaServer进程 (PID: $PID)"
#            else
#                echo "停止metaServer进程失败 (PID: $PID)"
#            fi
#        done
#    fi
#
#    # 查找dataServer相关进程
#    DATA_PIDS=$(jps -v | grep -i dataServer | awk '{print $1}')
#    if [ -n "$DATA_PIDS" ]; then
#        echo "发现残留的dataServer进程，PID: $DATA_PIDS"
#        for PID in $DATA_PIDS; do
#            kill -9 $PID 2>/dev/null
#            if [ $? -eq 0 ]; then
#                echo "已停止dataServer进程 (PID: $PID)"
#            else
#                echo "停止dataServer进程失败 (PID: $PID)"
#            fi
#        done
#    fi
#else
#    echo "jps 命令不可用，跳过Java进程查找"
#fi

echo "所有服务已停止"
read -p "按回车键继续..."
