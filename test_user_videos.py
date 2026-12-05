import os
import sys
import json
import time

# Force UTF-8 output on Windows to avoid cp1252 encoding errors
if hasattr(sys.stdout, 'reconfigure'):
    sys.stdout.reconfigure(encoding='utf-8', errors='replace')

sys.path.insert(0, r"c:\Users\user\.gemini\antigravity\scratch\QuickSave\app\src\main\python")

from downloader import download_video

test_dir = r"c:\Users\user\.gemini\antigravity\scratch\QuickSave\test_user_vids"
os.makedirs(test_dir, exist_ok=True)

# The 8 user-provided video links
test_cases = [
    ("Instagram Reel 1", "https://www.instagram.com/reel/DeG8bt_pDr0/?stkn=eTBndDFmc3BoZzU0"),
    ("Instagram Reel 2", "https://www.instagram.com/reel/Dd4nyJfifLY/?stkn=eHhkcTAzcml0Mnd1"),
    ("TikTok 1",         "https://vt.tiktok.com/ZSb4squQW/"),
    ("TikTok 2",         "https://vt.tiktok.com/ZSb4sVw7t/"),
    ("LinkedIn 1",       "https://lnkd.in/p/esEMSVTe"),
    ("LinkedIn 2",       "https://lnkd.in/p/e_UYaWiB"),
    ("Facebook 1",       "https://www.facebook.com/share/r/19PSr1zDTv/"),
    ("Facebook 2",       "https://www.facebook.com/share/r/1EqtLdJVjx/"),
]

results = []
for name, url in test_cases:
    print("=" * 60)
    print(f"TEST: {name}")
    print(f"URL:  {url}")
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
            results.append((name, "PASS", len(files)))
        else:
            print(f"  [FAIL] Empty downloads list")
            results.append((name, "FAIL - empty", 0))
    except Exception as e:
        elapsed = time.time() - start
        err_str = str(e)
        # Print first 400 chars only  
        short_err = err_str[:400].replace('\n', ' | ')
        print(f"  [FAIL] {elapsed:.1f}s | {short_err}")
        results.append((name, f"FAIL", 0))

print()
print("=" * 60)
print("FINAL SUMMARY")
print("=" * 60)
for name, status, count in results:
    icon = "[PASS]" if status == "PASS" else "[FAIL]"
    print(f"{icon} {name}: {status} ({count} file(s))")

passed = sum(1 for _, s, _ in results if s == "PASS")
print()
print(f"Result: {passed}/{len(results)} tests passed")
