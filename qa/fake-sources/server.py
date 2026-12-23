"""QA 用的假來源服務：依請求的日期從 CSV 讀資料，用和真實來源相同的格式回覆。

只給 QA 環境使用，不會進到正式的 jar。資料格式見 README「固定資料模式」。
本機直接執行：python qa/fake-sources/server.py <資料夾> [port]
"""

import csv
import io
import json
import re
import sys
import threading
import time
import zipfile
from datetime import date, datetime, time as dtime, timedelta, timezone
from decimal import Decimal
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, unquote, urlsplit
from zoneinfo import ZoneInfo

TAIPEI = timezone(timedelta(hours=8))
CHAT_ID = 1001
FAULT_MODES = {"error", "pending", "timeout", "partial", "wrong_date"}
SOURCES = {
    "TWSE_PRICE", "TPEX_PRICE", "TWSE_INSTITUTIONAL", "TPEX_INSTITUTIONAL", "TWSE_MARGIN", "TPEX_MARGIN",
    "TWSE_VALUATION", "TPEX_VALUATION", "TWSE_REVENUE", "TPEX_REVENUE", "MACRO", "YAHOO_MINUTE", "TELEGRAM",
    "FUGLE", "TWSE_MIS", "YAHOO", "ALPACA", "TWSE_EVENT", "TPEX_EVENT", "TWSE_INDEX_TR",
}
QUOTE_SOURCES = {"FUGLE": TAIPEI, "TWSE_MIS": TAIPEI, "YAHOO": ZoneInfo("America/New_York"),
                 "ALPACA": ZoneInfo("America/New_York")}
FILES = {
    "stocks": ["code", "name", "exchange"],
    "holidays": ["date"],
    "prices": ["date", "code", "open", "high", "low", "close", "volume", "amount", "step"],
    "institutional": ["date", "code", "foreign", "trust", "dealer"],
    "margin": ["date", "code", "margin", "margin_prev", "short", "short_prev"],
    "valuation": ["date", "code", "pe", "yield", "pb"],
    "revenue": ["year_month", "code", "revenue", "mom", "yoy"],
    "macro": ["year_month", "leading", "coincident", "lagging", "score", "light"],
    "minutes": ["date", "code", "time", "open", "high", "low", "close"],
    "quotes": ["source", "code", "date", "time", "price", "reference", "reference_date", "z"],
    "faults": ["source", "date", "mode"],
    "events": ["date", "code", "type", "prev_close", "reference"],
    "index_tr": ["date", "close", "step"],
}
EVENT_TYPES = {"DIVIDEND", "CAPITAL_REDUCTION", "PAR_VALUE_CHANGE", "SPLIT"}
# 沒有 index_tr.csv 時，每個有股價的日子都用這個報酬指數，007 的試算才有大盤可比
DEFAULT_INDEX_TR = Decimal("40000")
REQUIRED_FILES = {"stocks", "prices"}


class FixtureError(Exception):
    pass


# ---------------------------------------------------------------- 讀取 CSV ----


def read_rows(folder, name):
    path = folder / f"{name}.csv"
    if not path.exists():
        if name in REQUIRED_FILES:
            raise FixtureError(f"缺少 {name}.csv")
        return []
    with path.open(encoding="utf-8-sig", newline="") as f:
        lines = [line for line in f if line.strip() and not line.lstrip().startswith("#")]
    reader = csv.DictReader(lines)
    unknown = set(reader.fieldnames or []) - set(FILES[name])
    if unknown:
        raise FixtureError(f"{name}.csv 有不認得的欄位：{', '.join(sorted(map(str, unknown)))}")
    rows = []
    for row in reader:
        rows.append({key: (row.get(key) or "").strip() for key in FILES[name]})
    return rows


def expand_dates(text, holidays):
    """單一日期照用（即使是週末）；範圍 A..B 只展開平日，並跳過 holidays.csv。"""
    if ".." not in text:
        return [date.fromisoformat(text)]
    start, end = (date.fromisoformat(part.strip()) for part in text.split(".."))
    days = []
    while start <= end:
        if start.weekday() < 5 and start not in holidays:
            days.append(start)
        start += timedelta(days=1)
    return days


def expand_times(text):
    parts = [part.strip() for part in text.split("..")]
    minutes = [int(p[:2]) * 60 + int(p[3:5]) for p in parts]
    return range(minutes[0], minutes[-1] + 1)


def real(value):
    return None if value is None else float(value)


def number(text):
    return Decimal(text.replace(",", "")) if text else None


class Fixtures:
    def __init__(self, folder):
        self.stocks = {}
        for row in read_rows(folder, "stocks"):
            if row["exchange"] not in ("TWSE", "TPEX"):
                raise FixtureError(f"stocks.csv：{row['code']} 的 exchange 要是 TWSE 或 TPEX")
            self.stocks[row["code"]] = row
        holidays = {date.fromisoformat(row["date"]) for row in read_rows(folder, "holidays")}

        self.prices = {}
        for row in read_rows(folder, "prices"):
            self._check_code("prices", row["code"])
            close, step = number(row["close"]), number(row["step"]) or Decimal(0)
            for index, day in enumerate(expand_dates(row["date"], holidays)):
                bar = None
                if close is not None:
                    moved = {k: (number(row[k]) or close) + step * index for k in ("open", "high", "low", "close")}
                    volume = int(number(row["volume"]) or 0)
                    amount = number(row["amount"])
                    bar = {**moved, "volume": volume,
                           "amount": int(amount if amount is not None else moved["close"] * volume)}
                self.prices.setdefault(day, {})[row["code"]] = bar

        self.institutional = self._dated(folder, "institutional", holidays)
        self.margin = self._dated(folder, "margin", holidays)
        self.valuation = self._dated(folder, "valuation", holidays)
        self.revenue = read_rows(folder, "revenue")
        self.macro = read_rows(folder, "macro")
        self.minutes = {}
        for row in read_rows(folder, "minutes"):
            for day in expand_dates(row["date"], holidays):
                bars = self.minutes.setdefault((day, row["code"]), {})
                for minute in expand_times(row["time"]):
                    close = number(row["close"])
                    bars[minute] = None if close is None else {
                        k: number(row[k]) or close for k in ("open", "high", "low", "close")}
        self.quotes = quote_table(read_rows(folder, "quotes"))
        self.faults = [check_fault(row) for row in read_rows(folder, "faults")]
        self.events = []
        for row in read_rows(folder, "events"):
            self._check_code("events", row["code"])
            if row["type"] not in EVENT_TYPES:
                raise FixtureError(f"events.csv：{row['code']} 的 type 要是 {'、'.join(sorted(EVENT_TYPES))}")
            if number(row["prev_close"]) is None or number(row["reference"]) is None:
                raise FixtureError(f"events.csv：{row['code']} 的 prev_close、reference 必填")
            self.events.append({**row, "date": date.fromisoformat(row["date"])})
        index_rows = read_rows(folder, "index_tr")
        self.index_tr = {}
        if index_rows:
            for row in index_rows:
                close, step = number(row["close"]), number(row.get("step")) or Decimal(0)
                for index, day in enumerate(expand_dates(row["date"], holidays)):
                    self.index_tr[day] = close + step * index
        else:
            self.index_tr = {day: DEFAULT_INDEX_TR for day, bars in self.prices.items() if any(bars.values())}

    def _check_code(self, name, code):
        if code not in self.stocks:
            raise FixtureError(f"{name}.csv 的 {code} 沒有列在 stocks.csv")

    def _dated(self, folder, name, holidays):
        result = {}
        for row in read_rows(folder, name):
            self._check_code(name, row["code"])
            for day in expand_dates(row["date"], holidays):
                result.setdefault(day, {})[row["code"]] = row
        return result

    def of(self, table, day, exchange):
        """某一天、某個市場的資料，依代號排序。"""
        rows = table.get(day, {})
        return [(c, self.stocks[c]["name"], rows[c]) for c in sorted(rows) if self.stocks[c]["exchange"] == exchange]


def check_fault(row):
    if row.get("source") not in SOURCES:
        raise FixtureError(f"不認得的來源：{row.get('source')}")
    if row.get("mode") not in FAULT_MODES:
        raise FixtureError(f"不認得的 mode：{row.get('mode')}")
    day = row.get("date") or "*"
    if day != "*":
        date.fromisoformat(day)
    return {"source": row["source"], "date": day, "mode": row["mode"]}


def quote_table(rows):
    """{(來源, 代號): 報價}，後面的列蓋掉前面的。"""
    result = {}
    for raw in rows:
        row = {key: str(raw.get(key) or "").strip() for key in FILES["quotes"]}
        if row["source"] not in QUOTE_SOURCES:
            raise FixtureError(f"quotes：不認得的來源 {row['source']}")
        try:
            day = date.fromisoformat(row["date"])
            clock = dtime.fromisoformat(row["time"]) if row["time"] else None
            price, reference = number(row["price"]), number(row["reference"])
            reference_day = date.fromisoformat(row["reference_date"]) if row["reference_date"] else day
        except (ValueError, ArithmeticError) as e:
            raise FixtureError(f"quotes 的 {row['source']} {row['code']} 格式有錯：{e}") from e
        if not row["code"] or (price is not None and clock is None):
            raise FixtureError("quotes：code 必填，有 price 時 time 也必填")
        result[(row["source"], row["code"])] = {
            "day": day, "price": price, "reference": reference, "reference_day": reference_day, "z": row["z"] or "-",
            "at": datetime.combine(day, clock, QUOTE_SOURCES[row["source"]]) if price is not None else None}
    return result


class State:
    def __init__(self, folder):
        self.folder = folder
        self.lock = threading.Lock()
        self.stamp = None
        self.checked_at = 0.0
        self.fixtures = None
        self.faults = None  # None 代表使用 faults.csv；用控制介面設定後以這裡為準
        self.quotes = None  # None 代表使用 quotes.csv；用控制介面設定後以這裡為準
        self.messages = []
        self.requests = []
        self.subscriber = True

    def load(self):
        """檔案有變動就重新讀取，QA 改 CSV 不必重啟。每秒最多檢查一次，掛載的資料夾查詢很慢。"""
        with self.lock:
            if self.fixtures and time.monotonic() - self.checked_at < 1:
                return self.fixtures
            files = sorted(self.folder.glob("*.csv"))
            stamp = [(f.name, f.stat().st_mtime_ns, f.stat().st_size) for f in files]
            if stamp != self.stamp:
                self.fixtures = Fixtures(self.folder)
                self.stamp = stamp
            self.checked_at = time.monotonic()
            return self.fixtures

    def quote(self, source, code):
        table = self.load().quotes if self.quotes is None else self.quotes
        return table.get((source, code))

    def fault(self, source, day=None):
        active = self.load().faults if self.faults is None else self.faults
        for item in reversed(active):
            if item["source"] == source and item["date"] in ("*", day.isoformat() if day else "*"):
                return item["mode"]
        return None


# ---------------------------------------------------------------- 各來源的格式 ----


def comma(value):
    return f"{value:,}"


def money(value):
    return f"{value:,.2f}"


def roc_date(day):
    return f"{day.year - 1911}/{day.month:02d}/{day.day:02d}"


def roc_title(day):
    return f"{day.year - 1911}年{day.month:02d}月{day.day:02d}日"


def roc_month(text):
    year, month = text.split("-")
    return f"{int(year) - 1911}{int(month):02d}"


def signed(text):
    return int(number(text) or 0)


def buy_sell(net):
    """來源有買進、賣出、買賣超三欄，測試資料只給買賣超。"""
    return [comma(max(net, 0)), comma(max(-net, 0)), comma(net)]


TWSE_PRICE_FIELDS = ["證券代號", "證券名稱", "成交股數", "成交筆數", "成交金額", "開盤價", "最高價", "最低價", "收盤價",
                     "漲跌(+/-)", "漲跌價差", "最後揭示買價", "最後揭示買量", "最後揭示賣價", "最後揭示賣量", "本益比"]
TPEX_PRICE_FIELDS = ["代號", "名稱", "收盤 ", "漲跌", "開盤 ", "最高 ", "最低", "均價 ", "成交股數  ", " 成交金額(元)",
                     " 成交筆數 ", "最後買價", "最後買量(張數)", "最後賣價", "最後賣量(張數)", "發行股數 ", "次日 參考價 ",
                     "次日 漲停價 ", "次日 跌停價"]
TWSE_INST_FIELDS = ["證券代號", "證券名稱", "外陸資買進股數(不含外資自營商)", "外陸資賣出股數(不含外資自營商)",
                    "外陸資買賣超股數(不含外資自營商)", "外資自營商買進股數", "外資自營商賣出股數", "外資自營商買賣超股數",
                    "投信買進股數", "投信賣出股數", "投信買賣超股數", "自營商買賣超股數", "自營商買進股數(自行買賣)",
                    "自營商賣出股數(自行買賣)", "自營商買賣超股數(自行買賣)", "自營商買進股數(避險)",
                    "自營商賣出股數(避險)", "自營商買賣超股數(避險)", "三大法人買賣超股數"]
TWSE_MARGIN_FIELDS = ["代號", "名稱", "買進", "賣出", "現金償還", "前日餘額", "今日餘額", "次一營業日限額", "買進", "賣出",
                      "現券償還", "前日餘額", "今日餘額", "次一營業日限額", "資券互抵", "註記"]
TPEX_MARGIN_FIELDS = ["代號", "名稱", "前資餘額(張)", "資買", "資賣", "現償", "資餘額", "資屬證金", "資使用率(%)",
                      "資限額", "前券餘額(張)", "券賣", "券買", "券償", "券餘額", "券屬證金", "券使用率(%)", "券限額",
                      "資券相抵(張)", "備註"]
TWSE_VALUATION_FIELDS = ["證券代號", "證券名稱", "收盤價", "殖利率(%)", "股利年度", "本益比", "股價淨值比", "財報年/季"]
TPEX_VALUATION_FIELDS = ["股票代號", "公司名稱", "本益比", "每股股利", "股利年度", "殖利率(%)", "股價淨值比", "財報年/季"]


def twse_price_row(code, name, bar):
    if bar is None:
        return [code, name, "0", "0", "0", "--", "--", "--", "--", "<p> </p>", "0.00", "--", "0", "--", "0", "0.00"]
    ohlc = [money(bar[k]) for k in ("open", "high", "low", "close")]
    return [code, name, comma(bar["volume"]), "1", comma(bar["amount"]), *ohlc, "<p>X</p>", "0.00", "--", "0", "--",
            "0", "0.00"]


def tpex_price_row(code, name, bar):
    if bar is None:
        return [code, name, " ---", "--- ", "---", "---", "---", "0.00", "0", "0", "0", "0.00", "0", "0.00", "0",
                "10,000,000", "0.00", "0.00", "0.00"]
    o, h, l, c = (money(bar[k]) for k in ("open", "high", "low", "close"))
    return [code, name, c, "0.00 ", o, h, l, c, comma(bar["volume"]), comma(bar["amount"]), "1", c, "0", c, "0",
            "10,000,000", c, c, c]


def twse_inst_row(code, name, row):
    foreign, trust, dealer = (signed(row[k]) for k in ("foreign", "trust", "dealer"))
    return [code, name, *buy_sell(foreign), "0", "0", "0", *buy_sell(trust), comma(dealer), *buy_sell(dealer),
            "0", "0", "0", comma(foreign + trust + dealer)]


def tpex_inst_row(code, name, row):
    foreign, trust, dealer = (signed(row[k]) for k in ("foreign", "trust", "dealer"))
    return [code, name, *buy_sell(foreign), "0", "0", "0", *buy_sell(foreign), *buy_sell(trust), *buy_sell(dealer),
            "0", "0", "0", *buy_sell(dealer), comma(foreign + trust + dealer)]


def margin_values(row):
    today, short = signed(row["margin"]), signed(row["short"])
    previous = signed(row["margin_prev"]) if row["margin_prev"] else today
    short_previous = signed(row["short_prev"]) if row["short_prev"] else short
    return today, previous, short, short_previous


def twse_margin_row(code, name, row):
    today, previous, short, short_previous = map(comma, margin_values(row))
    return [code, name, "0", "0", "0", previous, today, "1,000,000", "0", "0", "0", short_previous, short,
            "1,000,000", "0", " "]


def tpex_margin_row(code, name, row):
    today, previous, short, short_previous = map(comma, margin_values(row))
    return [code, name, previous, "0", "0", "0", today, "0", "0.0", "1,000,000", short_previous, "0", "0", "0", short,
            "0", "0.0", "1,000,000", "0", ""]


def twse_valuation_row(code, name, row):
    return [code, name, "0.00", row["yield"] or "0.00", 114, row["pe"] or "-", row["pb"] or "0.00", "115/3"]


def tpex_valuation_row(code, name, row):
    return [code, name.ljust(16), row["pe"] or "N/A", "0.00000000", 114, row["yield"] or "0.00", row["pb"] or "0.00",
            "115Q3"]


def twse_body(source, day, rows):
    ymd = day.strftime("%Y%m%d")
    if not rows:
        return {"stat": "很抱歉，沒有符合條件的資料!", "total": 0}
    if source == "TWSE_PRICE":
        others = {"title": f"{roc_title(day)} 價格指數(臺灣證券交易所)", "fields": ["指數", "收盤指數"],
                  "data": [["發行量加權股價指數", "20,000.00"]]}
        title = f"{roc_title(day)} 每日收盤行情(全部(不含權證、牛熊證、可展延牛熊證))"
        return {"tables": [others, {"title": title, "fields": TWSE_PRICE_FIELDS, "data": rows}, {}],
                "type": "ALLBUT0999", "stat": "OK", "date": ymd}
    if source == "TWSE_MARGIN":
        statistics = {"title": f"{roc_title(day)} 信用交易統計", "fields": ["項目", "今日餘額"],
                      "data": [["融資(交易單位)", "0"]]}
        return {"stat": "OK", "date": ymd, "tables": [
            statistics, {"title": f"{roc_title(day)} 融資融券彙總 (全部)", "fields": TWSE_MARGIN_FIELDS, "data": rows}]}
    fields = TWSE_INST_FIELDS if source == "TWSE_INSTITUTIONAL" else TWSE_VALUATION_FIELDS
    return {"stat": "OK", "date": ymd, "title": roc_title(day), "fields": fields, "data": rows,
            "selectType": "ALL", "total": len(rows)}


def tpex_body(source, day, rows):
    titles = {"TPEX_PRICE": "上櫃股票行情", "TPEX_INSTITUTIONAL": "三大法人買賣明細資訊", "TPEX_MARGIN": "上櫃股票融資融券餘額",
              "TPEX_VALUATION": ""}
    groups = ["買進股數", "賣出股數", "買賣超股數"] * 7
    fields = {"TPEX_PRICE": TPEX_PRICE_FIELDS, "TPEX_MARGIN": TPEX_MARGIN_FIELDS, "TPEX_VALUATION": TPEX_VALUATION_FIELDS,
              "TPEX_INSTITUTIONAL": ["代號", "名稱", *groups, "三大法人買賣超股數合計"]}[source]
    table = {"title": titles[source], "date": roc_date(day), "totalCount": len(rows), "fields": fields, "data": rows}
    tables = [table]
    if source == "TPEX_PRICE":
        tables.append({"title": "管理股票", "totalCount": 0, "fields": fields, "data": []})
    return {"date": day.strftime("%Y%m%d"), "tables": tables, "stat": "ok"}


def roc_compact(day):
    return f"{day.year - 1911}{day.month:02d}{day.day:02d}"


# 007 公司事件：路徑 → (市場, 種類, 欄位, 日期格式)。欄位與日期格式照 2026-12-22 實際查到的真實表頭
EVENT_REPORTS = {
    "/twse/rwd/zh/exRight/TWT49U": ("TWSE", "DIVIDEND", [
        "資料日期", "股票代號", "股票名稱", "除權息前收盤價", "除權息參考價", "權值+息值", "權/息"], roc_title),
    "/twse/rwd/zh/reducation/TWTAUU": ("TWSE", "CAPITAL_REDUCTION", [
        "恢復買賣日期", "股票代號", "名稱", "停止買賣前收盤價格", "恢復買賣參考價", "漲停價格", "跌停價格"], roc_date),
    "/twse/rwd/zh/change/TWTB8U": ("TWSE", "PAR_VALUE_CHANGE", [
        "恢復買賣日期", "股票代號", "名稱", "停止買賣前收盤價格", "恢復買賣參考價", "漲停價格", "跌停價格"], roc_date),
    "/twse/rwd/zh/split/TWTCAU": ("TWSE", "SPLIT", [
        "恢復買賣日期", "ETF代號", "名稱", "分割(反分割)", "停止買賣前收盤價格", "恢復買賣參考價"], roc_date),
    "/tpex/www/zh-tw/bulletin/exDailyQ": ("TPEX", "DIVIDEND", [
        "除權息日期", "代號", "名稱", "除權息前收盤價", "除權息參考價"], roc_date),
    "/tpex/www/zh-tw/bulletin/revivt": ("TPEX", "CAPITAL_REDUCTION", [
        "恢復買賣日期", "股票代號", "名稱", "最後交易日之收盤價格", "減資恢復買賣開始日參考價格"], roc_compact),
    "/tpex/www/zh-tw/bulletin/pvChgRslt": ("TPEX", "PAR_VALUE_CHANGE", [
        "恢復買賣日期", "證券代號", "證券名稱", "最後交易日之收盤價格", "恢復買賣開始參考價"], roc_compact),
}


def event_row(fields, formatter, event, name):
    values = {"date": formatter(event["date"]), "code": event["code"], "name": name,
              "prev": money(number(event["prev_close"])), "ref": money(number(event["reference"]))}
    row = []
    for field in fields:
        if field.endswith("日期"):
            row.append(values["date"])
        elif field.endswith("代號"):
            row.append(values["code"])
        elif field.endswith("名稱"):
            row.append(values["name"])
        elif "收盤" in field:
            row.append(values["prev"])
        elif "參考價" in field:
            row.append(values["ref"])
        elif field == "分割(反分割)":
            row.append("分割")
        else:
            row.append("")
    return row


# 路徑 → (來源代號, 資料表名稱, 列格式)
DATED = {
    "/twse/rwd/zh/afterTrading/MI_INDEX": ("TWSE_PRICE", "prices", twse_price_row),
    "/twse/rwd/zh/fund/T86": ("TWSE_INSTITUTIONAL", "institutional", twse_inst_row),
    "/twse/rwd/zh/marginTrading/MI_MARGN": ("TWSE_MARGIN", "margin", twse_margin_row),
    "/twse/rwd/zh/afterTrading/BWIBBU_d": ("TWSE_VALUATION", "valuation", twse_valuation_row),
    "/tpex/www/zh-tw/afterTrading/dailyQuotes": ("TPEX_PRICE", "prices", tpex_price_row),
    "/tpex/www/zh-tw/insti/dailyTrade": ("TPEX_INSTITUTIONAL", "institutional", tpex_inst_row),
    "/tpex/www/zh-tw/margin/balance": ("TPEX_MARGIN", "margin", tpex_margin_row),
    "/tpex/www/zh-tw/afterTrading/peQryDate": ("TPEX_VALUATION", "valuation", tpex_valuation_row),
}
REVENUE = {
    "/twse-openapi/v1/opendata/t187ap05_L": ("TWSE_REVENUE", "TWSE"),
    "/tpex/openapi/v1/mopsfin_t187ap05_O": ("TPEX_REVENUE", "TPEX"),
}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    disable_nagle_algorithm = True
    wbufsize = -1  # 標頭和內容一起送出，補歷史時有上千個請求
    state = None

    def do_GET(self):
        self.handle_request(None)

    def do_POST(self):
        self.handle_request(self.read_body())

    def read_body(self):
        if self.headers.get("Transfer-Encoding", "").lower() != "chunked":
            return self.rfile.read(int(self.headers.get("Content-Length") or 0))
        body = b""
        while size := int(self.rfile.readline().split(b";")[0], 16):
            body += self.rfile.read(size)
            self.rfile.readline()
        self.rfile.readline()
        return body

    def do_PUT(self):
        self.do_POST()

    def handle_request(self, body):
        url = urlsplit(self.path)
        path = unquote(url.path)
        query = {k: v[0] for k, v in parse_qs(url.query).items()}
        try:
            if path.startswith("/__control/"):
                self.control(path.removeprefix("/__control/"), body)
                return
            self.state.requests.append(path)
            if path in DATED:
                self.dated(path, query)
            elif path in REVENUE:
                self.revenue(path)
            elif path in EVENT_REPORTS:
                self.event_report(path, query)
            elif path == "/twse/rwd/zh/TAIEX/MFI94U":
                self.total_return_index(query)
            elif path == "/twse/exchangeReport/STOCK_DAY":
                self.stock_day(query)
            elif path == "/mis":
                self.mis(query)
            elif path.startswith("/fugle/intraday/quote/"):
                self.fugle(path.rsplit("/", 1)[1])
            elif path == "/alpaca/v2/stocks/snapshots":
                self.alpaca(query)
            elif path.startswith("/yahoo/v8/finance/chart/") and "interval" not in query:
                self.yahoo_quote(path.rsplit("/", 1)[1])
            elif path.startswith("/yahoo/v8/finance/chart/"):
                self.yahoo(path.rsplit("/", 1)[1], query)
            elif path == "/macro/dataset":
                if not self.faulted("MACRO"):
                    link = f"http://{self.headers['Host']}/macro/download.zip"
                    self.reply({"success": True, "result": {"distribution": [{"resourceDownloadUrl": link}]}})
            elif path == "/macro/download.zip":
                self.macro_zip()
            elif path.startswith("/telegram/bot"):
                self.telegram(path, query, body)
            elif path in ("/twse/zh/", "/"):
                self.send(200, b"<html></html>", "text/html")
            else:
                self.reply({"error": f"not found: {path}"}, 404)
        except FixtureError as e:
            print(f"測試資料有誤：{e}", file=sys.stderr, flush=True)
            self.reply({"error": f"測試資料有誤：{e}"}, 500)
        except (ValueError, ArithmeticError) as e:
            print(f"無法處理 {self.path}：{e!r}", file=sys.stderr, flush=True)
            self.reply({"error": repr(e)}, 500)

    def faulted(self, source, day=None):
        """處理整個請求層級的故障，已處理就回傳 True。"""
        mode = self.state.fault(source, day)
        if mode == "error":
            self.reply({"error": "simulated failure"}, 500)
            return True
        if mode == "timeout":
            time.sleep(30)
            self.close_connection = True
            return True
        return False

    def dated(self, path, query):
        source, table, formatter = DATED[path]
        text = query["date"].replace("/", "")
        day = datetime.strptime(text, "%Y%m%d").date()
        if self.faulted(source, day):
            return
        fixtures = self.state.load()
        mode = self.state.fault(source, day)
        rows = [formatter(*item) for item in fixtures.of(getattr(fixtures, table), day, source[:4])]
        if mode == "pending":
            rows = []
        elif mode == "partial":
            rows = rows[:len(rows) // 2]
        shown = day - timedelta(days=1) if mode == "wrong_date" else day
        self.reply((twse_body if source.startswith("TWSE") else tpex_body)(source, shown, rows))

    def event_report(self, path, query):
        """007 除權息、減資、面額變更、分割。期間兩端都含；故障設定用 TWSE_EVENT、TPEX_EVENT，日期看 startDate。"""
        exchange, kind, fields, formatter = EVENT_REPORTS[path]
        start = datetime.strptime(query["startDate"].replace("/", ""), "%Y%m%d").date()
        end = datetime.strptime(query["endDate"].replace("/", ""), "%Y%m%d").date()
        source = f"{exchange}_EVENT"
        if self.faulted(source, start):
            return
        fixtures = self.state.load()
        rows = [event_row(fields, formatter, e, fixtures.stocks[e["code"]]["name"]) for e in sorted(
            fixtures.events, key=lambda e: (e["date"], e["code"]))
            if e["type"] == kind and start <= e["date"] <= end and fixtures.stocks[e["code"]]["exchange"] == exchange]
        if self.state.fault(source, start) == "pending":
            rows = []
        if exchange == "TPEX":
            self.reply({"date": f"{start:%Y%m%d}~{end:%Y%m%d}", "stat": "ok", "tables": [
                {"title": "", "totalCount": len(rows), "fields": fields, "data": rows, "summary": [], "notes": []}]})
        elif rows:
            self.reply({"stat": "OK", "title": "", "fields": fields, "data": rows, "total": len(rows)})
        else:
            self.reply({"stat": "很抱歉，沒有符合條件的資料!", "total": 0})

    def total_return_index(self, query):
        """007 加權股價報酬指數（含股利）的一個月份。故障設定用 TWSE_INDEX_TR。"""
        month = query["date"][:6]
        if self.faulted("TWSE_INDEX_TR"):
            return
        fixtures = self.state.load()
        days = sorted(d for d in fixtures.index_tr if d.strftime("%Y%m") == month)
        if self.state.fault("TWSE_INDEX_TR") == "pending" or not days:
            self.reply({"stat": "很抱歉，沒有符合條件的資料!", "total": 0})
            return
        rows = [[roc_date(d), money(fixtures.index_tr[d])] for d in days]
        self.reply({"stat": "OK", "date": query["date"], "title": f"{month[:4]}年{month[4:]}月 發行量加權股價報酬指數",
                    "fields": ["日　期", "發行量加權股價報酬指數"], "data": rows})

    def stock_day(self, query):
        """單一上市股票的整月日成交，app 替歷史不足的自選股補資料時使用。故障設定比照 TWSE_PRICE。"""
        month = query["date"][:6]
        if self.faulted("TWSE_PRICE"):
            return
        fixtures = self.state.load()
        code = query["stockNo"]
        rows = []
        if fixtures.stocks.get(code, {}).get("exchange") == "TWSE":
            for day in sorted(d for d in fixtures.prices if d.strftime("%Y%m") == month):
                bar = fixtures.prices[day].get(code)
                if bar:
                    ohlc = [money(bar[k]) for k in ("open", "high", "low", "close")]
                    rows.append([roc_date(day), comma(bar["volume"]), comma(bar["amount"]), *ohlc, "0.00", "1", ""])
        if not rows:
            self.reply({"stat": "很抱歉，沒有符合條件的資料!", "total": 0})
            return
        self.reply({"stat": "OK", "date": query["date"], "title": code, "data": rows, "fields": [
            "日期", "成交股數", "成交金額", "開盤價", "最高價", "最低價", "收盤價", "漲跌價差", "成交筆數", "註記"]})

    def revenue(self, path):
        source, exchange = REVENUE[path]
        if self.faulted(source):
            return
        fixtures = self.state.load()
        result = []
        for row in fixtures.revenue:
            stock = fixtures.stocks.get(row["code"])
            if stock and stock["exchange"] == exchange:
                result.append({"出表日期": "", "資料年月": roc_month(row["year_month"]), "公司代號": row["code"],
                               "公司名稱": stock["name"], "產業別": "", "營業收入-當月營收": row["revenue"],
                               "營業收入-上月比較增減(%)": row["mom"], "營業收入-去年同月增減(%)": row["yoy"], "備註": "-"})
        mode = self.state.fault(source)
        if mode == "pending":
            result = []
        elif mode == "partial":
            result = result[:len(result) // 2]
        self.reply(result)

    # 四個即時報價來源：依 quotes.csv 或 /__control/quotes 的內容，用真實來源的格式回覆

    def quote(self, source, code):
        return None if self.state.fault(source) == "pending" else self.state.quote(source, code)

    def mis(self, query):
        if self.faulted("TWSE_MIS"):
            return
        rows = []
        for channel in query.get("ex_ch", "").split("|"):
            # 真實來源查錯市場時會多一筆 c 是空字串的資料；這裡固定由上市那一筆回覆
            code = channel.removeprefix("tse_").removesuffix(".tw") if channel.startswith("tse_") else ""
            quote = self.quote("TWSE_MIS", code)
            if not quote:
                rows.append({"c": "", "z": "-"})
                continue
            traded = quote["price"] is not None
            at = quote["at"].strftime("%H:%M:%S") if traded else "09:00:00"
            row = {"c": code, "d": quote["day"].strftime("%Y%m%d"), "t": at, "z": quote["z"],
                   "v": "100" if traded else "0", "y": f"{quote['reference']:.4f}" if quote["reference"] else "-"}
            if traded:
                row["trade"] = {"t": at, "z": f"{quote['price']:.4f}"}
            rows.append(row)
        self.reply({"msgArray": rows, "rtcode": "0000", "rtmessage": "OK"})

    def fugle(self, code):
        if self.faulted("FUGLE"):
            return
        quote = self.quote("FUGLE", code)
        if not quote:
            self.reply({"statusCode": 404, "message": "Resource Not Found"}, 404)
            return
        # lastPrice（含試撮）和 previousClose（沒有除權息調整）故意給錯的值，用到就會被測出來
        body = {"date": quote["day"].isoformat(), "symbol": code, "lastPrice": 9999, "previousClose": 9999,
                "referencePrice": real(quote["reference"])}
        if quote["price"] is not None:
            micros = int(quote["at"].timestamp()) * 1_000_000
            body.update(closePrice=real(quote["price"]), closeTime=micros,
                        lastTrade={"price": real(quote["price"]), "size": 1, "time": micros})
        self.reply(body)

    def yahoo_quote(self, code):
        if self.faulted("YAHOO"):
            return
        quote = self.quote("YAHOO", code)
        if not quote:
            self.reply({"chart": {"result": None, "error": {"code": "Not Found"}}}, 404)
            return
        session = datetime.combine(quote["reference_day"], dtime(9, 30), QUOTE_SOURCES["YAHOO"])
        meta = {"symbol": code, "previousClose": real(quote["reference"]),
                "tradingPeriods": [[{"start": int(session.timestamp())}]]}
        if quote["price"] is not None:
            meta.update(regularMarketPrice=real(quote["price"]), regularMarketTime=int(quote["at"].timestamp()))
        self.reply({"chart": {"result": [{"meta": meta}], "error": None}})

    def alpaca(self, query):
        if self.faulted("ALPACA"):
            return
        result = {}
        for code in query.get("symbols", "").split(","):
            quote = self.quote("ALPACA", code)
            if quote and quote["price"] is not None:
                at = quote["at"].astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
                result[code] = {"latestTrade": {"p": real(quote["price"]), "t": at},
                                "latestQuote": {"ap": real(quote["price"]), "bp": 0}}
        self.reply(result)

    def yahoo(self, symbol, query):
        code = symbol.split(".")[0]
        start = datetime.fromtimestamp(int(query.get("period1", "0")), TAIPEI)
        day = start.date()
        if self.faulted("YAHOO_MINUTE", day):
            return
        fixtures = self.state.load()
        stock = fixtures.stocks.get(code)
        expected = {"TWSE": "TW", "TPEX": "TWO"}.get(stock["exchange"]) if stock else None
        bars = fixtures.minutes.get((day, code))
        if not bars or symbol != f"{code}.{expected}" or self.state.fault("YAHOO_MINUTE", day) == "pending":
            self.reply({"chart": {"result": None, "error": {
                "code": "Not Found", "description": "No data found, symbol may be delisted"}}}, 404)
            return
        midnight = datetime(day.year, day.month, day.day, tzinfo=TAIPEI)
        times = sorted(bars)
        quote = {k: [float(bars[t][k]) if bars[t] else None for t in times] for k in ("open", "high", "low", "close")}
        quote["volume"] = [1000 if bars[t] else None for t in times]
        self.reply({"chart": {"result": [{
            "meta": {"symbol": symbol, "gmtoffset": 28800, "exchangeTimezoneName": "Asia/Taipei", "dataGranularity": "1m"},
            "timestamp": [int((midnight + timedelta(minutes=t)).timestamp()) for t in times],
            "indicators": {"quote": [quote]}}], "error": None}})

    def macro_zip(self):
        lines = ['"Date","領先指標綜合指數","領先指標不含趨勢指數","同時指標綜合指數","同時指標不含趨勢指數",'
                 '"落後指標綜合指數","落後指標不含趨勢指數","景氣對策信號綜合分數","景氣對策信號"']
        for r in self.state.load().macro:
            cells = [r["year_month"].replace("-", ""), r["leading"], "", r["coincident"], "", r["lagging"], "", r["score"], r["light"]]
            lines.append(",".join(f'"{cell}"' for cell in cells))
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as z:
            z.writestr("景氣指標與燈號.csv", "\n".join(lines) + "\n")
        self.send(200, buffer.getvalue(), "application/zip")

    def telegram(self, path, query, body):
        method = path.rsplit("/", 1)[1]
        if method == "getUpdates":
            result = []
            if self.state.subscriber and int(query.get("offset", "0")) <= 1:
                result = [{"update_id": 1, "message": {"chat": {"id": CHAT_ID}, "text": "/start"}}]
            self.reply({"ok": True, "result": result})
            return
        message = json.loads(body)
        mode = self.state.fault("TELEGRAM")
        entry = {"chatId": str(message.get("chat_id")), "text": message.get("text", ""),
                 "receivedAt": datetime.now(TAIPEI).isoformat(timespec="seconds"), "delivered": mode != "error"}
        self.state.messages.append(entry)
        if not self.faulted("TELEGRAM"):
            self.reply({"ok": True, "result": {"message_id": len(self.state.messages)}})

    # ------------------------------------------------------------ QA 控制介面 ----

    def control(self, action, body):
        state = self.state
        if action == "health":
            state.load()
            self.reply({"ok": True})
        elif action == "messages" and self.command == "GET":
            self.reply(state.messages)
        elif action == "requests" and self.command == "GET":
            counts = {}
            for path in list(state.requests):
                key = re.sub(r"/bot[^/]+", "/bot", path)
                counts[key] = counts.get(key, 0) + 1
            self.reply(counts)
        elif action == "faults" and self.command == "GET":
            self.reply(state.load().faults if state.faults is None else state.faults)
        elif action == "faults":
            state.faults = [check_fault(row) for row in json.loads(body)]
            self.reply(state.faults)
        elif action == "quotes" and self.command != "GET":
            state.quotes = quote_table(json.loads(body))
            self.reply({"count": len(state.quotes)})
        elif action == "subscriber" and self.command != "GET":
            state.subscriber = bool(json.loads(body)["enabled"])
            self.reply({"enabled": state.subscriber})
        elif action == "reset" and self.command != "GET":
            state.faults, state.quotes, state.messages, state.requests, state.subscriber = None, None, [], [], True
            self.reply({"ok": True})
        else:
            self.reply({"error": "unknown control action"}, 404)

    def reply(self, payload, status=200):
        self.send(status, json.dumps(payload, ensure_ascii=False).encode("utf-8"), "application/json; charset=utf-8")

    def send(self, status, data, content_type):
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, fmt, *args):
        print(f"{self.command} {re.sub(r'/bot[^/]+', '/bot***', self.path)} {args[1] if len(args) > 1 else ''}", flush=True)


def main():
    folder = Path(sys.argv[1])
    port = int(sys.argv[2]) if len(sys.argv) > 2 else 8090
    Handler.state = State(folder)
    Handler.state.load()  # 測試資料有錯就不啟動
    print(f"假來源服務已啟動：port {port}，資料夾 {folder}", flush=True)
    ThreadingHTTPServer(("0.0.0.0", port), Handler).serve_forever()


if __name__ == "__main__":
    main()
