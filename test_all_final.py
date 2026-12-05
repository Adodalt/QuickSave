import os
import sys
import json
import re
import traceback
import requests
import urllib.parse

HEADERS = {
    'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/121.0.0.0 Safari/537.36',
    'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8',
    'Accept-Language': 'en-US,en;q=0.9',
}

def expand_url(url):
    """Expand shortened URLs and follow redirects to obtain canonical URL"""
    try:
        session = requests.Session()
        session.headers.update(HEADERS)
        resp = session.head(url, allow_redirects=True, timeout=10)
        if resp.url:
            return resp.url
    except Exception:
        pass
    try:
        session = requests.Session()
        session.headers.update(HEADERS)
        resp = session.get(url, allow_redirects=True, timeout=10, stream=True)
        if resp.url:
            return resp.url
    except Exception:
        pass
    return url

def scrape_fallback_media(url, output_dir):
    """Fallback web scraper for image & video posts when extractors fail"""
    session = requests.Session()
    session.headers.update(HEADERS)
    
    resp = session.get(url, allow_redirects=True, timeout=15)
    html = resp.text
    final_url = resp.url
    
    media_urls = []
    
    # 1. Search OpenGraph video tags
    og_videos = re.findall(r'<meta[^>]+(?:property|name)=["\'](?:og:video|og:video:secure_url|twitter:player)["\'][^>]+content=["\']([^"\']+)["\']', html, re.IGNORECASE)
    for v in og_videos:
        v_clean = v.replace('&amp;', '&')
        if v_clean not in media_urls:
            media_urls.append(v_clean)
            
    # 2. Search OpenGraph image tags
    og_images = re.findall(r'<meta[^>]+(?:property|name)=["\'](?:og:image|og:image:secure_url|twitter:image)["\'][^>]+content=["\']([^"\']+)["\']', html, re.IGNORECASE)
    for img in og_images:
        img_clean = img.replace('&amp;', '&')
        if img_clean not in media_urls and not img_clean.endswith('.ico') and 'logo' not in img_clean.lower():
            media_urls.append(img_clean)

    # 3. If Instagram post URL, try embed page fallback
    if 'instagram.com' in url or 'instagram.com' in final_url:
        match = re.search(r'instagram\.com/p/([^/?#]+)', url) or re.search(r'instagram\.com/p/([^/?#]+)', final_url)
        if match:
            shortcode = match.group(1)
            embed_url = f"https://www.instagram.com/p/{shortcode}/embed/captioned/"
            e_resp = session.get(embed_url, timeout=10)
            e_imgs = re.findall(r'<img[^>]+src=["\']([^"\']+)["\']', e_resp.text)
            for e_img in e_imgs:
                e_clean = e_img.replace('&amp;', '&')
                if ('scontent' in e_clean or 'cdninstagram' in e_clean) and e_clean not in media_urls:
                    media_urls.append(e_clean)

    # 4. If LinkedIn URL, use OpenGraph API fallback if blocked by auth
    if 'linkedin.com' in url or 'lnkd.in' in url or 'linkedin.com' in final_url:
        try:
            micro_resp = session.get(f"https://api.microlink.io/?url={urllib.parse.quote(url)}", timeout=10)
            if micro_resp.status_code == 200:
                data = micro_resp.json().get('data', {})
                img_data = data.get('image', {})
                if isinstance(img_data, dict) and img_data.get('url'):
                    m_url = img_data['url']
                    if m_url not in media_urls and not m_url.endswith('.ico'):
                        media_urls.append(m_url)
        except Exception:
            pass

    # 5. Direct image links search in page
    if not media_urls:
        img_pattern = r'https://[^\s"\'<>]+\.(?:jpg|jpeg|png|webp)(?:\?[^\s"\'<>]*)?'
        found_imgs = re.findall(img_pattern, html, re.IGNORECASE)
        for img in found_imgs:
            img_clean = img.replace('&amp;', '&')
            if ('licdn.com' in img_clean or 'scontent' in img_clean or 'cdninstagram' in img_clean or 'tiktokcdn' in img_clean or 'ytimg' in img_clean) and img_clean not in media_urls:
                media_urls.append(img_clean)
                if len(media_urls) >= 5:
                    break

    if not media_urls:
        raise Exception(f"No media found via scraper on {final_url}")
        
    downloads = []
    base_id = re.sub(r'[^a-zA-Z0-9_]', '_', final_url.split('/')[-1] or final_url.split('/')[-2] or "media")
    
    for idx, media_url in enumerate(media_urls):
        try:
            head_resp = session.get(media_url, stream=True, timeout=10)
            content_type = head_resp.headers.get('Content-Type', '').lower()
            ext = 'mp4' if 'video' in content_type else ('png' if 'png' in content_type else ('webp' if 'webp' in content_type else 'jpg'))
            
            if 'image' not in content_type and 'video' not in content_type:
                parsed_path = urllib.parse.urlparse(media_url).path
                ext_match = re.search(r'\.(jpg|jpeg|png|webp|mp4|gif)', parsed_path, re.IGNORECASE)
                if ext_match:
                    ext = ext_match.group(1).lower()

            filename = f"{base_id}_{idx+1}.{ext}" if len(media_urls) > 1 else f"{base_id}.{ext}"
            filepath = os.path.join(output_dir, filename)
            
            with open(filepath, 'wb') as f:
                for chunk in head_resp.iter_content(chunk_size=8192):
                    if chunk:
                        f.write(chunk)
                        
            if os.path.exists(filepath) and os.path.getsize(filepath) > 500:
                downloads.append({"filepath": filepath, "title": f"QuickSave_{base_id}"})
        except Exception:
            continue
            
    if not downloads:
        raise Exception(f"Failed to download scraped media files from {final_url}")
        
    return json.dumps({"downloads": downloads})

def download_video(url, output_dir, files_dir=""):
    expanded_url = expand_url(url)
    
    cookies_file = os.path.join(files_dir, "cookies.txt") if files_dir else ""
    has_cookies = cookies_file and os.path.exists(cookies_file)
    
    ydl_opts = {
        'format': 'b/best',
        'outtmpl': os.path.join(output_dir, '%(id)s.%(ext)s'),
        'quiet': True,
        'no_warnings': True,
        'nocheckcertificate': True,
        'extractor_args': {
            'youtube': {'player_client': ['android', 'ios', 'web']},
            'facebook': {'api_version': 'v18.0'}
        },
    }
    
    if has_cookies:
        ydl_opts['cookiefile'] = cookies_file
        
    yt_trace = ""
    gal_trace = ""
    
    # Tier 1: Try yt-dlp on expanded URL
    try:
        import yt_dlp
        with yt_dlp.YoutubeDL(ydl_opts) as ydl:
            info = ydl.extract_info(expanded_url, download=True)
            downloads = []
            entries = info.get('entries', [info]) if info else []
            if entries is None:
                entries = [info]

            for entry in entries:
                if entry is None: continue
                filename = ydl.prepare_filename(entry)
                if 'requested_downloads' in entry and len(entry['requested_downloads']) > 0:
                    filename = entry['requested_downloads'][0].get('filepath', filename)
                title = entry.get('title', info.get('title', 'QuickSave_Media'))
                if os.path.exists(filename) and os.path.getsize(filename) > 0:
                    downloads.append({"filepath": filename, "title": title})
            
            if downloads:
                return json.dumps({"downloads": downloads})
    except Exception as yt_err:
        yt_trace = traceback.format_exc()

    # Tier 2: Try gallery-dl on expanded URL
    try:
        import gallery_dl.config
        import gallery_dl.job
        
        gallery_dl.config.load()
        gallery_dl.config.set(("extractor",), "base-directory", output_dir)
        gallery_dl.config.set(("extractor",), "directory", [""])
        gallery_dl.config.set(("extractor",), "filename", "{id}_{num}.{extension}")
        if has_cookies:
            gallery_dl.config.set(("extractor",), "cookies", cookies_file)
        
        before_files = set(os.listdir(output_dir))
        job = gallery_dl.job.DownloadJob(expanded_url)
        job.run()
        after_files = set(os.listdir(output_dir))
        new_files = after_files - before_files
        
        if new_files:
            downloads = []
            for fname in new_files:
                filepath = os.path.join(output_dir, fname)
                title = os.path.splitext(fname)[0]
                if os.path.exists(filepath) and os.path.getsize(filepath) > 0:
                    downloads.append({"filepath": filepath, "title": title})
            if downloads:
                return json.dumps({"downloads": downloads})
    except Exception as gal_err:
        gal_trace = traceback.format_exc()

    # Tier 3: Web Scraper fallback for image/video posts
    try:
        return scrape_fallback_media(expanded_url, output_dir)
    except Exception as scrape_err:
        scrape_trace = traceback.format_exc()
        
        full_err = f"yt-dlp error:\n{yt_trace}\n\ngallery-dl error:\n{gal_trace}\n\nScraper error:\n{scrape_trace}"
        safe_msg = full_err.replace(cookies_file, "<COOKIES_FILE>") if has_cookies else full_err
        raise Exception(safe_msg)

# Test runner
urls = [
    ("Facebook post", "https://www.facebook.com/share/r/1F2G6fh7Uy/"),
    ("TikTok images", "https://vt.tiktok.com/ZSbNYJGGR/"),
    ("LinkedIn images", "https://lnkd.in/p/e3_FnB5Y"),
    ("Instagram images", "https://www.instagram.com/p/DdtzyEKCOmT/?stkn=dXFjcGI0NmR3azBu"),
    ("YouTube images", "https://youtube.com/shorts/8-VSZmCjE8o?si=F67nAVSv9S67OkfU")
]

test_dir = r"c:\Users\user\.gemini\antigravity\scratch\QuickSave\test_dl_final"
os.makedirs(test_dir, exist_ok=True)

for name, url in urls:
    print("==================================================")
    print(f"Testing {name}: {url}")
    try:
        res = download_video(url, test_dir)
        print(f"SUCCESS: {res}")
    except Exception as e:
        print(f"FAILED: {e}")
