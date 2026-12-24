#!/usr/bin/env bash
# 觸發後端的背景工作並等到結束：run-job.sh screener（每日篩選）、tuning（每週策略調整）或 snapshot（007 試算資料）。
# 需要 BASE_URL、TRIGGER_TOKEN；screener 的 LAST_CHANCE=true 時「尚未公布」算失敗。
# 每分鐘查一次狀態不能省：Render 免費方案 15 分鐘沒有外部請求就會停掉服務，背景工作會跟著中斷。
set -euo pipefail

case "${1:-}" in
  screener) path=/api/screener/runs ;;
  tuning) path=/api/strategy/tuning-runs ;;
  snapshot) path=/api/my-strategy/snapshot-runs ;;
  *)
    echo "用法：run-job.sh screener|tuning|snapshot" >&2
    exit 2
    ;;
esac

WAKE_SECONDS=${WAKE_SECONDS:-600}
POLL_SECONDS=${POLL_SECONDS:-60}
# 進度幾次沒有變化就重新觸發。還在跑時會回覆同一筆；服務重啟過時會接手，從已存好的進度繼續
STUCK_POLLS=${STUCK_POLLS:-5}
MAX_ERRORS=${MAX_ERRORS:-15}
# 調整要讓給每日選股（409 或 INTERRUPTED），最多等這麼多次
MAX_YIELDS=${MAX_YIELDS:-120}
# 來源失敗時，等幾分鐘再觸發，會從已存好的進度繼續。超過次數，或開始後超過這段時間就放棄（workflow 上限 5 小時）
SOURCE_RETRY_SECONDS=${SOURCE_RETRY_SECONDS:-180}
MAX_SOURCE_RETRIES=${MAX_SOURCE_RETRIES:-10}
SOURCE_RETRY_DEADLINE=${SOURCE_RETRY_DEADLINE:-14400}

if [ -z "${TRIGGER_TOKEN:-}" ]; then
  echo "::error::沒有設定 Secret SCREENER_TRIGGER_TOKEN"
  exit 1
fi

# 憑證從標準輸入傳給 curl，不會出現在命令列。輸出最後一行是 HTTP 狀態碼，連不到時是 000
call() {
  printf 'header = "Authorization: Bearer %s"\n' "$TRIGGER_TOKEN" |
    curl -sS --max-time 60 -K - -w '\n%{http_code}' "$@" || true
}

field() {
  jq -r "$1" <<<"$body" | tr -d '\r'
}

# 失敗的來源代號，不是來源造成的就是空的。每週調整的回應沒有 failedSource，只寫在訊息開頭
failed_source() {
  field '.failedSource // (.message // "" | capture("^來源 (?<code>[A-Z_]+) ").code) // ""'
}

yields=0
yield_to_screener() {
  yields=$((yields + 1))
  if [ "$yields" -gt "$MAX_YIELDS" ]; then
    echo "::error::一直是每日選股的時段，這次沒有完成。請在平日 09:00～21:30 或週末再執行"
    exit 1
  fi
  id=""
  sleep "$POLL_SECONDS"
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
source_retries=0
while true; do
  if [ -z "$id" ] || [ "$stuck" -ge "$STUCK_POLLS" ]; then
    response=$(call -X POST "$BASE_URL$path")
    stuck=0
  else
    response=$(call "$BASE_URL$path/$id")
  fi
  code=${response##*$'\n'}
  body=${response%$'\n'*}

  if [ "$code" = 401 ]; then
    echo "::error::憑證不正確：GitHub Secret 和 Render 的環境變數要相同"
    exit 1
  fi
  if [ "$code" = 409 ]; then
    [ "$last" = 409 ] || echo "$(date -u +%H:%M:%S) 讓給每日選股，等待中"
    last=409
    errors=0
    yield_to_screener
    continue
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
  id=$(field .id)
  status=$(field .status)
  line=$(field '"#\(.id) \(.dataDate) \(.status) \(.step)"')
  if [ "$line" = "$last" ]; then
    stuck=$((stuck + 1))
  else
    echo "$(date -u +%H:%M:%S) $line"
    last=$line
    stuck=0
  fi
  case "$status" in
    RUNNING) sleep "$POLL_SECONDS" ;;
    INTERRUPTED) yield_to_screener ;; # 讓給每日選股或服務重啟，再觸發會從已補好的歷史繼續
    FAILED)
      source=$(failed_source)
      if [ -z "$source" ] || [ "$source_retries" -ge "$MAX_SOURCE_RETRIES" ] ||
        [ "$((SECONDS + SOURCE_RETRY_SECONDS))" -ge "$SOURCE_RETRY_DEADLINE" ]; then
        break
      fi
      source_retries=$((source_retries + 1))
      echo "$(date -u +%H:%M:%S) 來源 $source 失敗，$SOURCE_RETRY_SECONDS 秒後再觸發（第 $source_retries 次，最多 $MAX_SOURCE_RETRIES 次）"
      id=""
      stuck=0
      sleep "$SOURCE_RETRY_SECONDS"
      ;;
    *) break ;;
  esac
done

if [ "$1" = snapshot ]; then
  if [ "$status" = COMPLETED ]; then
    echo "試算資料已更新：$(field '.message // ""')"
    exit 0
  fi
  echo "::error::試算資料更新失敗：$(field '.message // "沒有說明"')"
  exit 1
fi

if [ "$1" = tuning ]; then
  if [ "$status" = COMPLETED ]; then
    echo "調整完成：$(field .decision)，換上的版本：$(field '.adoptedVersion // "無"')"
    exit 0
  fi
  echo "::error::調整失敗：$(field '.message // "沒有說明"')"
  exit 1
fi

source=$(field '.failedSource // "無"')
notification=$(field .notification)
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
