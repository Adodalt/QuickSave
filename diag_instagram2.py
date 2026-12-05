"""Quick check: does the Instagram page JS contain embedded image URLs?"""
import sys, re, requests, json

if hasattr(sys.stdout, 'reconfigure'):
    sys.stdout.reconfigure(encoding='utf-8', errors='replace')

HEADERS = {
    'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/121.0.0.0 Safari/537.36',
    'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
    'Accept-Language': 'en-US,en;q=0.9',
}
session = requests.Session()
session.headers.update(HEADERS)
url = "https://www.instagram.com/p/DecyhUzDj7Q/?img_index=2"

r = session.get(url, allow_redirects=True, timeout=15)
html = r.text

# Search for display_url patterns in the JS payload
print("=== Looking for display_url in page JS ===")
display_urls = re.findall(r'"display_url"\s*:\s*"([^"]+)"', html)
print(f"display_url matches: {len(display_urls)}")
for i, u in enumerate(display_urls[:10]):
    decoded = u.encode().decode('unicode_escape', errors='replace')
    print(f"  [{i}] {decoded[:150]}")

# Search for image_versions2 patterns
print("\n=== Looking for image_versions2 in page JS ===")
iv2 = re.findall(r'"image_versions2"', html)
print(f"image_versions2 matches: {len(iv2)}")

# Search for candidate URLs (Instagram uses this for image lists)
print("\n=== Looking for candidate image URLs ===")
candidates = re.findall(r'"url"\s*:\s*"(https?:\\u002F\\u002F[^"]*(?:scontent|cdninstagram|fbcdn)[^"]*)"', html)
print(f"candidate URL matches: {len(candidates)}")
for i, u in enumerate(candidates[:10]):
    decoded = u.encode().decode('unicode_escape', errors='replace')
    print(f"  [{i}] {decoded[:150]}")

# Broader search for fbcdn/scontent URLs (escaped)
print("\n=== Looking for escaped CDN URLs ===")
cdn_escaped = re.findall(r'https?:\\u002F\\u002F[^"]*(?:scontent|cdninstagram|fbcdn\.net)[^"]*', html)
print(f"Escaped CDN URL matches: {len(cdn_escaped)}")
for i, u in enumerate(cdn_escaped[:10]):
    decoded = u.encode().decode('unicode_escape', errors='replace')
    print(f"  [{i}] {decoded[:150]}")

# Check for any scontent references at all
print("\n=== Any 'scontent' references in page? ===")
sc_count = html.count('scontent')
print(f"'scontent' occurrences: {sc_count}")

# Try __a=1 endpoint
print("\n=== Trying __a=1 endpoint ===")
try:
    a1_url = "https://www.instagram.com/p/DecyhUzDj7Q/?__a=1&__d=dis"
    a1r = session.get(a1_url, timeout=10)
    print(f"Status: {a1r.status_code}")
    if a1r.status_code == 200:
        try:
            data = a1r.json()
            print(f"JSON keys: {list(data.keys())[:10]}")
        except:
            print(f"Not JSON. First 200 chars: {a1r.text[:200]}")
    else:
        print(f"Body: {a1r.text[:200]}")
except Exception as e:
    print(f"Failed: {e}")
