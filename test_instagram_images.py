"""Test Instagram carousel image download with the oEmbed fix"""
import os, sys, json, time

if hasattr(sys.stdout, 'reconfigure'):
    sys.stdout.reconfigure(encoding='utf-8', errors='replace')

sys.path.insert(0, r"c:\Users\user\.gemini\antigravity\scratch\QuickSave\app\src\main\python")
from downloader import download_video

test_dir = r"c:\Users\user\.gemini\antigravity\scratch\QuickSave\test_instagram_images"
os.makedirs(test_dir, exist_ok=True)

url = "https://www.instagram.com/p/DecyhUzDj7Q/?img_index=2&srtk=MXZ3aWV1aHM4N2JlYw=="

print("=" * 60)
print(f"Testing Instagram carousel image download")
print(f"URL: {url}")
print("=" * 60)

start = time.time()
try:
    result = download_video(url, test_dir)
    elapsed = time.time() - start
    data = json.loads(result)
    files = data.get("downloads", [])
    if files:
        for f in files:
            filepath = f["filepath"]
            if os.path.exists(filepath):
                size = os.path.getsize(filepath)
                print(f"[PASS] Downloaded: {filepath}")
                print(f"       Size: {size:,} bytes ({size/1024:.1f} KB)")
                print(f"       Title: {f.get('title', 'unknown')}")
                if size < 20000:
                    print(f"       [WARNING] File is small - might be a logo!")
                else:
                    print(f"       [OK] File size looks like a real image")
            else:
                print(f"[FAIL] File not found: {filepath}")
        print(f"\nCompleted in {elapsed:.1f}s")
    else:
        print(f"[FAIL] Empty downloads list")
except Exception as e:
    elapsed = time.time() - start
    print(f"[FAIL] {elapsed:.1f}s")
    print(f"Error: {str(e)[:500]}")
