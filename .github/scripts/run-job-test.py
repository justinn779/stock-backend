"""用假後端測試 run-job.sh。需要 bash、curl、jq：python3 .github/scripts/run-job-test.py"""
import json
import os
import subprocess
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

SCRIPT = Path(__file__).with_name("run-job.sh")


def run(id, status, **fields):
    return 200, {"id": id, "dataDate": "2026-12-18", "status": status, "step": "BACKFILL 87/180", **fields}


SOURCE_FAILED = {"failedSource": "TPEX_PRICE"}
TUNING_FAILED = {"message": "來源 TPEX_PRICE 無法取得或不完整，已補好的歷史會保留"}


class RunJobTest(unittest.TestCase):
    def job(self, name, *responses, **env):
        """依序回覆 responses，最後一個會重複。回傳結束代碼、輸出、觸發次數。"""
        requests = []

        class Handler(BaseHTTPRequestHandler):
            def answer(self):
                if self.path == "/api/symbols":
                    code, body = 200, []
                else:
                    code, body = responses[min(len(requests), len(responses) - 1)]
                    requests.append((self.command, self.path))
                data = json.dumps(body).encode()
                self.send_response(code)
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            do_GET = do_POST = answer

            def log_message(self, *args):
                pass

        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            result = subprocess.run(
                ["bash", str(SCRIPT), name], capture_output=True, text=True, encoding="utf-8", timeout=60,
                env={**os.environ, "BASE_URL": f"http://127.0.0.1:{server.server_port}", "TRIGGER_TOKEN": "x",
                     "POLL_SECONDS": "0", "SOURCE_RETRY_SECONDS": "0", **env})
        finally:
            server.shutdown()
            server.server_close()
        return result.returncode, result.stdout + result.stderr, sum(m == "POST" for m, _ in requests)

    def test_source_failure_is_retriggered_until_done(self):
        for name, failed, done in (("screener", SOURCE_FAILED, {"notification": "SENT"}),
                                   ("tuning", TUNING_FAILED, {"decision": "KEPT_CHECK_FAILED"})):
            with self.subTest(name):
                code, output, posts = self.job(name, run(1, "RUNNING"), run(1, "FAILED", **failed),
                                               run(2, "RUNNING"), run(2, "FAILED", **failed),
                                               run(3, "COMPLETED", **done))
                self.assertEqual((0, 3), (code, posts), output)
                self.assertIn("來源 TPEX_PRICE 失敗", output)

    def test_source_retries_are_limited(self):
        for name, failed in (("screener", SOURCE_FAILED), ("tuning", TUNING_FAILED)):
            with self.subTest(name):
                code, output, posts = self.job(name, run(1, "FAILED", **failed), MAX_SOURCE_RETRIES="2")
                self.assertEqual((1, 3), (code, posts), output)
                self.assertIn("::error::", output)
        code, output, posts = self.job("screener", run(1, "FAILED", **SOURCE_FAILED), SOURCE_RETRY_DEADLINE="0")
        self.assertEqual((1, 1), (code, posts), output)

    def test_other_failures_stop_immediately(self):
        for name, failed in (("screener", {"failedSource": None}), ("tuning", {"message": "發生未預期的錯誤"}),
                             ("tuning", {"message": None})):
            with self.subTest(name):
                code, output, posts = self.job(name, run(1, "FAILED", **failed))
                self.assertEqual((1, 1), (code, posts), output)

    def test_yields_to_daily_screener(self):
        busy = 409, {"code": "SCREENER_PRIORITY"}
        code, output, posts = self.job("tuning", busy, run(1, "RUNNING"), run(1, "INTERRUPTED"), busy,
                                       run(2, "RUNNING"), (500, {}), run(2, "COMPLETED", decision="ADOPTED",
                                                                         adoptedVersion="v2"))
        self.assertEqual((0, 4), (code, posts), output)
        self.assertIn("v2", output)
        code, output, _ = self.job("tuning", busy, MAX_YIELDS="1")
        self.assertEqual(1, code, output)

    def test_unauthorized_stops_immediately(self):
        code, output, posts = self.job("screener", (401, {}))
        self.assertEqual((1, 1), (code, posts), output)


if __name__ == "__main__":
    unittest.main()
