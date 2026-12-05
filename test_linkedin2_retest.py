import os
import sys
import json
import time

if hasattr(sys.stdout, 'reconfigure'):
    sys.stdout.reconfigure(encoding='utf-8', errors='replace')

sys.path.insert(0, r"c:\Users\user\.gemini\antigravity\scratch\QuickSave\app\src\main\python")
from downloader import download_video

test_dir = r"c:\Users\user\.gemini\antigravity\scratch\QuickSave\test_user_vids"
os.makedirs(test_dir, exist_ok=True)

print("=" * 60)
print("RE-TEST: LinkedIn 2 (was failing due to illegal filename chars)")
url = "https://lnkd.in/p/e_UYaWiB"
print(f"URL: {url}")
start = time.time()
try:
    res = download_video(url, test_dir)
    elapsed = time.time() - start
    data = json.loads(res)
    files = data.get("downloads", [])
    if files:
        for f in files:
            size = os.path.getsize(f["filepath"]) if os.path.exists(f["filepath"]) else 0
            print(f"  [PASS] {f['filepath']} ({size:,} bytes) in {elapsed:.1f}s")
    else:
        print("  [FAIL] Empty downloads list")
except Exception as e:
    elapsed = time.time() - start
    short_err = str(e)[:500].replace('\n', ' | ')
    print(f"  [FAIL] {elapsed:.1f}s | {short_err}")
