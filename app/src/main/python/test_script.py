import os
import json
from downloader import download_video

links = [
    "https://x.com/0m0lara/status/2098083828996686066?s=48",
    "https://vt.tiktok.com/ZSqyUJRVc/",
    "https://www.instagram.com/p/DdW_BjeiBxj/?stkn=MTEwOGN4MXhpNWFyYg=="
]

output_dir = os.path.join(os.getcwd(), "test_output")
os.makedirs(output_dir, exist_ok=True)

for link in links:
    print(f"\n--- Testing Link: {link} ---")
    try:
        res = download_video(link, output_dir)
        print("Success!")
        print(res)
    except Exception as e:
        print("Failed!")
        print(e)
