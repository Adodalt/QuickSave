import requests
import urllib.parse
import re

HEADERS = {
    'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/121.0.0.0 Safari/537.36',
    'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8',
}

# Test LinkedIn
li_url = "https://lnkd.in/p/e3_FnB5Y"
session = requests.Session()
session.headers.update(HEADERS)
resp = session.get(li_url, allow_redirects=True)
print("LinkedIn Final URL:", resp.url)

if "session_redirect=" in resp.url:
    parsed = urllib.parse.parse_qs(urllib.parse.urlparse(resp.url).query)
    target = parsed.get("session_redirect", [""])[0]
    print("Unwrapped LinkedIn target:", target)
    target_clean = urllib.parse.unquote(target).split("?")[0]
    print("Clean target:", target_clean)
    res2 = session.get(target_clean)
    print("Target page status:", res2.status_code)
    og_imgs = re.findall(r'<meta[^>]+(?:property|name)=["\'](?:og:image|twitter:image)["\'][^>]+content=["\']([^"\']+)["\']', res2.text, re.IGNORECASE)
    print("LinkedIn OG Images:", og_imgs)

print("="*50)
# Test Instagram Embed
ig_url = "https://www.instagram.com/p/DdtzyEKCOmT/?stkn=dXFjcGI0NmR3azBu"
match = re.search(r'instagram\.com/p/([^/?#]+)', ig_url)
if match:
    shortcode = match.group(1)
    embed_url = f"https://www.instagram.com/p/{shortcode}/embed/captioned/"
    print("IG Embed URL:", embed_url)
    res_ig = session.get(embed_url)
    print("IG Embed status:", res_ig.status_code)
    ig_imgs = re.findall(r'<img[^>]+src=["\']([^"\']+)["\']', res_ig.text)
    print("Found img srcs in embed:", [i for i in ig_imgs if 'scontent' in i or 'cdninstagram' in i])
    og_ig = re.findall(r'<meta[^>]+(?:property|name)=["\'](?:og:image|twitter:image)["\'][^>]+content=["\']([^"\']+)["\']', res_ig.text, re.IGNORECASE)
    print("IG Embed OG images:", og_ig)
