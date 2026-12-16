#!/usr/bin/env bash
# 觸發每日篩選並等到結束。需要 BASE_URL、TRIGGER_TOKEN；LAST_CHANCE=true 時「尚未公布」算失敗。
# 每分鐘查一次狀態不能省：Render 免費方案 15 分鐘沒有外部請求就會停掉服務，背景工作會跟著中斷。
set -euo pipefail

WAKE_SECONDS=${WAKE_SECONDS:-600}
POLL_SECONDS=${POLL_SECONDS:-60}
# 進度幾次沒有變化就重新觸發。還在跑時會回覆同一筆；服務重啟過時會接手，從已存好的進度繼續
STUCK_POLLS=${STUCK_POLLS:-5}
MAX_ERRORS=${MAX_ERRORS:-15}

if [ -z "${TRIGGER_TOKEN:-}" ]; then
  echo "::error::沒有設定 Secret SCREENER_TRIGGER_TOKEN"
  exit 1
fi

# 憑證從標準輸入傳給 curl，不會出現在命令列。輸出最後一行是 HTTP 狀態碼，連不到時是 000
call() {
  printf 'header = "Authorization: Bearer %s"\n' "$TRIGGER_TOKEN" |
    curl -sS --max-time 60 -K - -w '\n%{http_code}' "$@" || true
}

echo "喚醒後端"
deadline=$((SECONDS + WAKE_SECONDS))
until curl -fsS --max-time 60 -o /dev/null "$BASE_URL/api/symbols"; do
  if [ "$SECONDS" -ge "$deadline" ]; then
    echo "::error::後端在 $WAKE_SECONDS 秒內沒有醒來"
    exit 1
  fi
  sleep 10
done

id=""
last=""
errors=0
stuck=0
while true; do
  if [ -z "$id" ] || [ "$stuck" -ge "$STUCK_POLLS" ]; then
    response=$(call -X POST "$BASE_URL/api/screener/runs")
    stuck=0
  else
    response=$(call "$BASE_URL/api/screener/runs/$id")
  fi
  code=${response##*$'\n'}
  body=${response%$'\n'*}

  if [ "$code" = 401 ]; then
    echo "::error::憑證不正確：GitHub Secret 和 Render 的環境變數要相同"
    exit 1
  fi
  if [ "$code" != 200 ] && [ "$code" != 202 ]; then
    errors=$((errors + 1))
    echo "$(date -u +%H:%M:%S) 後端沒有正常回應（HTTP $code，連續第 $errors 次）"
    if [ "$errors" -ge "$MAX_ERRORS" ]; then
      echo "::error::後端連續 $errors 次沒有正常回應"
      exit 1
    fi
    sleep "$POLL_SECONDS"
    continue
  fi

  errors=0
  id=$(jq -r .id <<<"$body" | tr -d '\r')
  status=$(jq -r .status <<<"$body" | tr -d '\r')
  source=$(jq -r '.failedSource // "無"' <<<"$body" | tr -d '\r')
  notification=$(jq -r .notification <<<"$body" | tr -d '\r')
  line=$(jq -r '"#\(.id) \(.dataDate) \(.status) \(.step)"' <<<"$body" | tr -d '\r')
  if [ "$line" = "$last" ]; then
    stuck=$((stuck + 1))
  else
    echo "$(date -u +%H:%M:%S) $line"
    last=$line
    stuck=0
  fi
  [ "$status" = RUNNING ] || break
  sleep "$POLL_SECONDS"
done

case "$status" in
  COMPLETED)
    echo "清單已發布，推播：$notification"
    if [ "$notification" = FAILED ]; then
      echo "::warning::清單已發布，但 Telegram 推播沒有成功"
    fi
    ;;
  NON_TRADING_DAY) echo "不是交易日，沒有清單" ;;
  EXPIRED) echo "::warning::已經過了開盤時間，只補齊資料，不產生清單" ;;
  WAITING_SOURCE)
    if [ "${LAST_CHANCE:-false}" = true ]; then
      echo "::error::到開盤前仍未公布或不完整的來源：$source"
      exit 1
    fi
    echo "來源尚未公布：$source，下一次排程會再試"
    ;;
  *)
    echo "::error::篩選失敗，來源：$source"
    exit 1
    ;;
esac
