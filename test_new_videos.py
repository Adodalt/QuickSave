import os
import sys
import json
import traceback

sys.path.insert(0, r"c:\Users\user\.gemini\antigravity\scratch\QuickSave\app\src\main\python")

from downloader import download_video

test_links = [
    ("Instagram 1", "https://www.instagram.com/reel/DeG8bt_pDr0/?stkn=eTBndDFmc3BoZzU0"),
    ("Instagram 2", "https://www.instagram.com/reel/Dd4nyJfifLY/?stkn=eHhkcTAzcml0Mnd1"),
    ("TikTok 1", "https://vt.tiktok.com/ZSb4squQW/"),
    ("TikTok 2", "https://vt.tiktok.com/ZSb4sVw7t/"),
    ("LinkedIn 1", "https://lnkd.in/p/esEMSVTe"),
    ("LinkedIn 2", "https://lnkd.in/p/e_UYaWiB"),
    ("Facebook 1", "https://www.facebook.com/share/r/19PSr1zDTv/"),
    ("Facebook 2", "https://www.facebook.com/share/r/1EqtLdJVjx/")
]

out_dir = r"c:\Users\user\.gemini\antigravity\scratch\QuickSave\test_videos_out"
os.makedirs(out_dir, exist_ok=True)

results = {}

for name, url in test_links:
    print("==================================================")
    print(f"Testing {name}: {url}")
    try:
        res = download_video(url, out_dir)
        print(f"SUCCESS {name}: {res}")
        results[name] = ("SUCCESS", res)
    except Exception as e:
        err_msg = str(e)
        print(f"FAILED {name}: {err_msg}")
        results[name] = ("FAILED", err_msg)

print("\n================ FINAL SUMMARY ================")
for name, (status, detail) in results.items():
    print(f"{name}: {status} => {detail[:150]}")
