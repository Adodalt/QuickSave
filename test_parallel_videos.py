import os
import sys
import json
import threading

sys.path.insert(0, r"c:\Users\user\.gemini\antigravity\scratch\QuickSave\app\src\main\python")

from downloader import download_video

test_links = [
    ("TikTok 2", "https://vt.tiktok.com/ZSb4sVw7t/"),
    ("LinkedIn 1", "https://lnkd.in/p/esEMSVTe"),
    ("LinkedIn 2", "https://lnkd.in/p/e_UYaWiB"),
    ("Facebook 1", "https://www.facebook.com/share/r/19PSr1zDTv/"),
    ("Facebook 2", "https://www.facebook.com/share/r/1EqtLdJVjx/")
]

out_dir = r"c:\Users\user\.gemini\antigravity\scratch\QuickSave\test_parallel_out"
os.makedirs(out_dir, exist_ok=True)

def run_test(name, url):
    print(f"[{name}] Starting download for {url}")
    try:
        res = download_video(url, out_dir)
        print(f"[{name}] SUCCESS: {res}")
    except Exception as e:
        print(f"[{name}] FAILED: {e}")

threads = []
for name, url in test_links:
    t = threading.Thread(target=run_test, args=(name, url))
    t.start()
    threads.append(t)

for t in threads:
    t.join()

print("\n--- ALL PARALLEL TESTS FINISHED ---")
