#!/bin/bash
# ============================================================
#  log-monitor 설치 스크립트 (EC2에서 sudo 로 실행)
#  사용법: sudo bash install.sh
# ============================================================
set -euo pipefail

INSTALL_DIR="/opt/log-monitor"
JAR="target/log-monitor-1.0.0.jar"
SERVICE_NAME="log-monitor"

echo "=== log-monitor 설치 시작 ==="

# 설치 디렉토리 생성
mkdir -p "$INSTALL_DIR"

# JAR 복사
if [ ! -f "$JAR" ]; then
    echo "[ERROR] JAR 파일이 없습니다. 먼저 빌드하세요: mvn clean package"
    exit 1
fi
cp "$JAR" "$INSTALL_DIR/log-monitor.jar"
echo "✓ JAR 복사 완료"

# 설정 파일: 없으면 기본값으로 생성
if [ ! -f "$INSTALL_DIR/application.properties" ]; then
    cp src/main/resources/application.properties "$INSTALL_DIR/application.properties"
    echo "✓ 설정 파일 생성: $INSTALL_DIR/application.properties"
    echo ""
    echo "[중요] Webhook URL 을 설정하세요:"
    echo "  sudo vi $INSTALL_DIR/application.properties"
    echo "  → teams.webhook.url=https://..."
else
    echo "✓ 기존 설정 파일 유지: $INSTALL_DIR/application.properties"
fi

# systemd 서비스 등록
cp log-monitor.service "/etc/systemd/system/${SERVICE_NAME}.service"
systemctl daemon-reload
systemctl enable "$SERVICE_NAME"

# Webhook URL 이 설정된 경우에만 즉시 시작
WEBHOOK_URL=$(grep -oP '(?<=teams\.webhook\.url=).+' "$INSTALL_DIR/application.properties" || true)
if [ -n "$WEBHOOK_URL" ]; then
    systemctl restart "$SERVICE_NAME"
    echo "✓ 서비스 시작 완료"
    echo ""
    echo "상태 확인:  sudo systemctl status $SERVICE_NAME"
    echo "실시간 로그: sudo journalctl -u $SERVICE_NAME -f"
else
    echo ""
    echo "[주의] teams.webhook.url 이 비어 있습니다."
    echo "  설정 후 수동 시작: sudo systemctl start $SERVICE_NAME"
fi

echo ""
echo "=== 설치 완료 ==="
