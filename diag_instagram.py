"""Diagnose Instagram carousel image download - what URLs are we actually getting?"""
import os, sys, re, json, requests, urllib.parse

if hasattr(sys.stdout, 'reconfigure'):
    sys.stdout.reconfigure(encoding='utf-8', errors='replace')

HEADERS = {
    'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/121.0.0.0 Safari/537.36',
    'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8',
    'Accept-Language': 'en-US,en;q=0.9',
}

url = "https://www.instagram.com/p/DecyhUzDj7Q/?img_index=2"
shortcode = "DecyhUzDj7Q"
session = requests.Session()
session.headers.update(HEADERS)

print("=" * 60)
print("1) Direct page fetch - what does Instagram serve?")
r = session.get(url, allow_redirects=True, timeout=15)
print(f"   Status: {r.status_code}, Final URL: {r.url}")
print(f"   Redirected to login? {'login' in r.url.lower()}")
print(f"   Page length: {len(r.text)} chars")

# Check og:image
og = re.findall(r'<meta[^>]+content=["\']([^"\']+)["\'][^>]+property=["\']og:image["\']', r.text, re.IGNORECASE)
og2 = re.findall(r'<meta[^>]+property=["\']og:image["\'][^>]+content=["\']([^"\']+)["\']', r.text, re.IGNORECASE)
og_all = og + og2
print(f"   og:image tags found: {len(og_all)}")
for u in og_all[:3]:
    print(f"     {u[:150]}")

print()
print("=" * 60)
print("2) Embed page - what images does it contain?")
embed_url = f"https://www.instagram.com/p/{shortcode}/embed/captioned/"
er = session.get(embed_url, timeout=10)
print(f"   Status: {er.status_code}, Page length: {len(er.text)} chars")

# Find ALL image URLs
all_imgs = re.findall(r'<img[^>]+src=["\']([^"\']+)["\']', er.text, re.IGNORECASE)
print(f"   Total <img> tags: {len(all_imgs)}")
for i, img in enumerate(all_imgs):
    is_cdn = 'scontent' in img or 'cdninstagram' in img
    is_logo = 'static' in img.lower() or 'logo' in img.lower() or 'glyph' in img.lower() or 'sprite' in img.lower()
    label = "CDN" if is_cdn else ("LOGO/STATIC" if is_logo else "OTHER")
    print(f"   [{label}] img[{i}]: {img[:150]}")

# Also look for CDN URLs in the raw HTML (in JS, data attrs, etc.)
cdn_urls = re.findall(r'(https?://(?:scontent|cdninstagram)[^\s"\'<>\\]+)', er.text)
print(f"\n   CDN URLs in raw HTML: {len(cdn_urls)}")
for i, cu in enumerate(cdn_urls[:10]):
    # Unescape unicode
    cu_clean = cu.encode().decode('unicode_escape', errors='ignore') if '\\u' in cu else cu
    print(f"   cdn[{i}]: {cu_clean[:150]}")

print()
print("=" * 60)
print("3) oEmbed API - does it give us a thumbnail?")
oembed = f"https://www.instagram.com/api/v1/oembed/?url={urllib.parse.quote(url)}"
try:
    oer = session.get(oembed, timeout=10)
    print(f"   Status: {oer.status_code}")
    if oer.status_code == 200:
        data = oer.json()
        print(f"   thumbnail_url: {data.get('thumbnail_url', 'NONE')[:150]}")
        print(f"   title: {data.get('title', 'NONE')[:80]}")
        print(f"   media_id: {data.get('media_id', 'NONE')}")
except Exception as e:
    print(f"   Failed: {e}")

print()
print("=" * 60)
print("4) yt-dlp info extraction (no download)")
try:
    import yt_dlp
    ydl_opts = {'quiet': True, 'no_warnings': True, 'skip_download': True}
    with yt_dlp.YoutubeDL(ydl_opts) as ydl:
        info = ydl.extract_info(url, download=False)
        if info:
            print(f"   extractor: {info.get('extractor')}")
            print(f"   _type: {info.get('_type')}")
            entries = info.get('entries', [info]) or [info]
            print(f"   entries: {len(entries)}")
            for i, e in enumerate(entries[:5]):
                if e:
                    print(f"   entry[{i}]: id={e.get('id')} ext={e.get('ext')} url={str(e.get('url',''))[:80]}")
        else:
            print("   No info returned")
except Exception as e:
    print(f"   Failed: {str(e)[:300]}")

print()
print("=" * 60)
print("5) GraphQL API probe")
try:
    # Instagram GraphQL for post info (public, no auth needed for some endpoints)
    gql_url = f"https://www.instagram.com/graphql/query/?query_hash=b3055c01b4b222b8a47dc12b090e4e64&variables=%7B%22shortcode%22%3A%22{shortcode}%22%7D"
    gr = session.get(gql_url, timeout=10)
    print(f"   Status: {gr.status_code}")
    if gr.status_code == 200:
        gdata = gr.json()
        media = gdata.get('data', {}).get('shortcode_media', {})
        if media:
            typename = media.get('__typename', 'unknown')
            print(f"   __typename: {typename}")
            edges = media.get('edge_sidecar_to_children', {}).get('edges', [])
            print(f"   carousel edges: {len(edges)}")
            for i, edge in enumerate(edges[:5]):
                node = edge.get('node', {})
                print(f"   edge[{i}]: display_url={str(node.get('display_url',''))[:100]}")
        else:
            print("   No shortcode_media in response")
    else:
        print(f"   Response: {gr.text[:200]}")
except Exception as e:
    print(f"   Failed: {str(e)[:200]}")
