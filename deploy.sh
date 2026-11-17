#!/bin/bash
# tpcoworkhub Docker 构建与部署脚本
# 镜像源: docker.1panel.live (国内加速)
# Maven源: 阿里云 (maven.aliyun.com)

set -e

echo "========================================="
echo "  tpcoworkhub Docker 构建与部署"
echo "========================================="

# 由 Compose 构建其实际引用的镜像，避免构建 :1.0.0 却继续运行 :latest。
echo ""
echo "[1/2] 构建应用镜像 ..."
docker compose build app
echo "  应用镜像构建完成"

# 启动所有服务
echo ""
echo "[2/2] 启动容器服务 (MySQL + App) ..."
docker compose up -d

echo ""
echo "========================================="
echo "  部署完成！"
echo "  应用地址: http://localhost:8080"
echo "  MySQL: 127.0.0.1:3306"
echo "========================================="
echo ""
echo "常用命令:"
echo "  查看日志:  docker compose logs -f app"
echo "  停止服务:  docker compose down"
echo "  重启服务:  docker compose restart"
echo "  删除数据:  docker compose down -v"
