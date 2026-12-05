import sys
from downloader import download_video
import traceback
import json

urls = [
    "https://www.facebook.com/share/r/1F2G6fh7Uy/",
    "https://vt.tiktok.com/ZSbNYJGGR/",
    "https://lnkd.in/p/e3_FnB5Y",
    "https://www.instagram.com/p/DdtzyEKCOmT/?stkn=dXFjcGI0NmR3azBu",
    "https://youtube.com/shorts/8-VSZmCjE8o?si=F67nAVSv9S67OkfU"
]

for url in urls:
    print(f"\n--- Testing: {url} ---")
    try:
        res = download_video(url, "test_output")
        print(f"Success: {json.dumps(json.loads(res), indent=2)}")
    except Exception as e:
        print(f"Failed: {e}")
