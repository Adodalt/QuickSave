import os
import sys
import json
import traceback
import urllib.request

# Add app python directory to sys.path
sys.path.insert(0, r"c:\Users\user\.gemini\antigravity\scratch\QuickSave\app\src\main\python")

from downloader import download_video

urls = [
    ("Facebook post", "https://www.facebook.com/share/r/1F2G6fh7Uy/"),
    ("TikTok images", "https://vt.tiktok.com/ZSbNYJGGR/"),
    ("LinkedIn images", "https://lnkd.in/p/e3_FnB5Y"),
    ("Instagram images", "https://www.instagram.com/p/DdtzyEKCOmT/?stkn=dXFjcGI0NmR3azBu"),
    ("YouTube images", "https://youtube.com/shorts/8-VSZmCjE8o?si=F67nAVSv9S67OkfU")
]

test_dir = r"c:\Users\user\.gemini\antigravity\scratch\QuickSave\test_dl"
os.makedirs(test_dir, exist_ok=True)

for name, url in urls:
    print("==================================================")
    print(f"Testing {name}: {url}")
    try:
        res = download_video(url, test_dir)
        print(f"SUCCESS: {res}")
    except Exception as e:
        print(f"FAILED: {e}")
