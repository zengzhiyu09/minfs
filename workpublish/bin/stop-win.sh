#!/bin/env bash

## 停止项目 (Windows版本)
echo "正在停止项目 (Windows)..."

# 设置工作目录
WORK_DIR="$(cd "$(dirname "$0")" && pwd)"

# 停止所有 metaServer 进程
echo "停止metaServer进程..."
for PORT in 8000 8001 8002; do
    echo "正在停止运行在端口 $PORT 的metaServer..."

    # Windows 系统使用 PowerShell 获取 PID
    PID=$(powershell -Command "Get-NetTCPConnection -LocalPort $PORT -ErrorAction SilentlyContinue | Select-Object -ExpandProperty OwningProcess -First 1" 2>/dev/null)

    if [ -n "$PID" ] && [ "$PID" != "" ]; then
        echo "找到metaServer进程 PID: $PID"
        taskkill //F //PID $PID > /dev/null 2>&1
        if [ $? -eq 0 ]; then
            echo "已停止metaServer进程 (PID: $PID, PORT: $PORT)"
        else
            echo "停止metaServer进程失败 (PID: $PID, PORT: $PORT)"
        fi
    else
        echo "未找到运行在端口 $PORT 的metaServer进程"
    fi
done

# 停止所有 dataServer 进程
echo "停止dataServer进程..."
for PORT in 9000 9001 9002 9003; do
    echo "正在停止运行在端口 $PORT 的dataServer..."

    # Windows 系统使用 PowerShell 获取 PID
    PID=$(powershell -Command "Get-NetTCPConnection -LocalPort $PORT -ErrorAction SilentlyContinue | Select-Object -ExpandProperty OwningProcess -First 1" 2>/dev/null)

    if [ -n "$PID" ] && [ "$PID" != "" ]; then
        echo "找到dataServer进程 PID: $PID"
        taskkill //F //PID $PID > /dev/null 2>&1
        if [ $? -eq 0 ]; then
            echo "已停止dataServer进程 (PID: $PID, PORT: $PORT)"
        else
            echo "停止dataServer进程失败 (PID: $PID, PORT: $PORT)"
        fi
    else
        echo "未找到运行在端口 $PORT 的dataServer进程"
    fi
done

# 使用 tasklist 和 taskkill 的备用方法
echo "检查是否有残留的Java进程..."

# 查找包含metaServer关键字的Java进程
META_PIDS=$(tasklist | grep -i "java" | grep -i "metaServer" | awk '{print $2}')
if [ -n "$META_PIDS" ]; then
    echo "发现残留的metaServer进程，PID: $META_PIDS"
    for PID in $META_PIDS; do
        taskkill //F //PID $PID > /dev/null 2>&1
        if [ $? -eq 0 ]; then
            echo "已停止metaServer进程 (PID: $PID)"
        else
            echo "停止metaServer进程失败 (PID: $PID)"
        fi
    done
fi

# 查找包含dataServer关键字的Java进程
DATA_PIDS=$(tasklist | grep -i "java" | grep -i "dataServer" | awk '{print $2}')
if [ -n "$DATA_PIDS" ]; then
    echo "发现残留的dataServer进程，PID: $DATA_PIDS"
    for PID in $DATA_PIDS; do
        taskkill //F //PID $PID > /dev/null 2>&1
        if [ $? -eq 0 ]; then
            echo "已停止dataServer进程 (PID: $PID)"
        else
            echo "停止dataServer进程失败 (PID: $PID)"
        fi
    done
fi

echo "所有服务已停止"
read -p "按回车键继续..."
