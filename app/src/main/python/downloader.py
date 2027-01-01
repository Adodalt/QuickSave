import json
import os
import re
import traceback
import urllib.parse

import requests
import yt_dlp

# Browser-like headers used ONLY for explicit shortener expansion and HTML/oEmbed fallback
# (never passed into yt-dlp's http_headers, which would override yt-dlp's native per-client headers).
BROWSER_HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
        "AppleWebKit/537.36 (KHTML, like Gecko) "
        "Chrome/124.0.0.0 Safari/537.36"
    ),
    "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
    "Accept-Language": "en-US,en;q=0.9",
}

# Known Instagram logo/placeholder URL patterns to reject when extracting /p/ photo posts
INSTAGRAM_LOGO_PATTERNS = (
    "static.cdninstagram.com",
    "/static/",
    "instagram-brand",
    "glyph-logo",
    "app_icon",
    "/images/ico/",
    "favicon",
    "logo_",
    "wordmark",
    "f_logo_",
    "sprite",
    "transparent.png",
    "base64,",
    "data:image/",
)

# Only expand genuine redirect/shortener domains so canonical URLs (/shorts/, /reel/, etc.)
# are never redirected into consent walls or login interstitials.
SHORTENER_DOMAINS = (
    "vm.tiktok.com",
    "vt.tiktok.com",
    "lnkd.in",
    "t.co",
    "fb.watch",
    "fb.me",
    "redd.it",
    "instagr.am",
    "ig.me",
    "bit.ly",
    "tinyurl.com",
)

VIDEO_EXTENSIONS = {".mp4", ".m4v", ".webm", ".mkv", ".mov"}
IMAGE_EXTENSIONS = {".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".svg"}
MIN_VIDEO_BYTES = 10_240  # 10 KB minimum for a real video container
MIN_AUDIO_BYTES = 2_048   # 2 KB minimum for a real audio stream


def is_instagram_logo(url: str) -> bool:
    """Return True if a URL points to an Instagram brand logo/placeholder."""
    lower = url.lower()
    return any(pattern in lower for pattern in INSTAGRAM_LOGO_PATTERNS)


def is_youtube_url(url: str) -> bool:
    lower = url.lower()
    return any(
        host in lower
        for host in ("youtube.com/", "youtu.be/", "music.youtube.com/", "m.youtube.com/")
    )


def is_explicit_video_url(url: str) -> bool:
    """Return True when the URL structurally targets a video (Shorts, Reels, Watch, TikTok video, etc.)."""
    lower = url.lower()
    if any(
        pat in lower
        for pat in (
            "youtube.com/shorts/",
            "youtube.com/watch",
            "youtube.com/live/",
            "youtu.be/",
            "instagram.com/reel/",
            "instagram.com/reels/",
            "instagram.com/tv/",
            "instagram.com/share/reel/",
            "fb.watch/",
            "facebook.com/reel/",
            "facebook.com/watch",
            "facebook.com/share/r/",
            "facebook.com/share/v/",
            "vimeo.com/",
            "dailymotion.com/video/",
            "clips.twitch.tv/",
        )
    ):
        return True
    if "facebook.com/" in lower and "/videos/" in lower:
        return True
    if "tiktok.com/" in lower and "/photo/" not in lower:
        return True
    return False


def _unwrap_interstitial_url(url: str) -> str:
    """Unwrap YouTube consent / login redirect wrappers back to their canonical target URL."""
    try:
        parsed = urllib.parse.urlparse(url)
        host = parsed.netloc.lower()
        if "consent.youtube.com" in host:
            params = urllib.parse.parse_qs(parsed.query)
            cont = params.get("continue", [None])[0]
            if cont:
                return cont
    except Exception:
        pass
    return url


def _is_interstitial_redirect(url: str) -> bool:
    lower = url.lower()
    return any(
        marker in lower
        for marker in (
            "consent.youtube.com",
            "consent.google.com",
            "/accounts/login",
            "instagram.com/accounts/",
            "facebook.com/login",
        )
    )


def normalize_and_expand_url(url: str) -> str:
    """Normalize URL and expand genuine shorteners while preserving /shorts/, /reel/, and query params."""
    clean = (url or "").strip()
    if not clean:
        return clean

    clean = _unwrap_interstitial_url(clean)
    parsed = urllib.parse.urlparse(clean)
    host = parsed.netloc.lower()

    # Do NOT send HEAD/GET to canonical platform URLs — preserves /shorts/?si= and /reel/?evlk=
    if not any(host == d or host.endswith("." + d) for d in SHORTENER_DOMAINS):
        return clean

    session = requests.Session()
    session.headers.update(BROWSER_HEADERS)
    for method in ("head", "get"):
        try:
            kwargs = {"allow_redirects": True, "timeout": 10}
            if method == "get":
                kwargs["stream"] = True
            resp = getattr(session, method)(clean, **kwargs)
            resolved = resp.url or ""
            resp.close()
            if resolved:
                unwrapped = _unwrap_interstitial_url(resolved)
                if not _is_interstitial_redirect(unwrapped):
                    return unwrapped
        except Exception:
            continue
    return clean


# Backwards-compatible alias
expand_url = normalize_and_expand_url


def _has_rejected_header(head: bytes) -> bool:
    """Reject HTML, JSON, XML, M3U playlists, and image container headers."""
    stripped = head.lstrip().lower()
    if stripped.startswith((b"<!doctype", b"<html", b"<?xml", b"<svg", b"{", b"[", b"#extm3u")):
        return True
    # JPEG, PNG, GIF, BMP, WEBP
    if head.startswith((b"\xff\xd8\xff", b"\x89PNG\r\n\x1a\n", b"GIF87a", b"GIF89a", b"BM")):
        return True
    if len(head) >= 12 and head[:4] == b"RIFF" and head[8:12] == b"WEBP":
        return True
    return False


def is_valid_video_file(filepath: str) -> bool:
    """Verify file exists, has non-trivial size, and starts with a real video container signature."""
    if not filepath or not os.path.exists(filepath):
        return False
    size = os.path.getsize(filepath)
    if size < MIN_VIDEO_BYTES:
        return False
    try:
        with open(filepath, "rb") as f:
            head = f.read(256)
        if len(head) < 12 or _has_rejected_header(head):
            return False
        # MP4 / M4V / MOV / 3GP (ISO BMFF)
        if head[4:8] in (b"ftyp", b"moov", b"mdat", b"wide", b"free"):
            return True
        # WebM / Matroska (EBML)
        if head[:4] == b"\x1a\x45\xdf\xa3":
            return True
        # FLV
        if head[:3] == b"FLV":
            return True
        # AVI
        if head[:4] == b"RIFF" and head[8:12] == b"AVI ":
            return True
        # Ogg
        if head[:4] == b"OggS":
            return True
        # MPEG-TS (sync byte 0x47 every 188 bytes)
        if len(head) >= 189 and head[0] == 0x47 and head[188] == 0x47:
            return True
        return False
    except Exception:
        return False


def is_valid_audio_file(filepath: str) -> bool:
    """Verify file exists, has non-trivial size, and starts with a valid audio container signature."""
    if not filepath or not os.path.exists(filepath):
        return False
    if os.path.getsize(filepath) < MIN_AUDIO_BYTES:
        return False
    try:
        with open(filepath, "rb") as f:
            head = f.read(32)
        if len(head) < 8 or _has_rejected_header(head):
            return False
        # M4A / MP4 audio
        if head[4:8] in (b"ftyp", b"moov", b"mdat"):
            return True
        # WebM / Matroska audio
        if head[:4] == b"\x1a\x45\xdf\xa3":
            return True
        # Ogg / Opus
        if head[:4] == b"OggS":
            return True
        # ADTS AAC or MP3
        if head[:3] == b"ID3" or (head[0] == 0xFF and (head[1] & 0xE0) == 0xE0):
            return True
        return False
    except Exception:
        return False


def is_valid_image_file(filepath: str) -> bool:
    """Verify file exists and begins with a valid image signature (not HTML/JSON)."""
    if not filepath or not os.path.exists(filepath) or os.path.getsize(filepath) < 512:
        return False
    try:
        with open(filepath, "rb") as f:
            head = f.read(16)
        if head.startswith((b"\xff\xd8\xff", b"\x89PNG\r\n\x1a\n", b"GIF87a", b"GIF89a")):
            return True
        if len(head) >= 12 and head[:4] == b"RIFF" and head[8:12] == b"WEBP":
            return True
        return False
    except Exception:
        return False


def is_cookie_expired(trace_str: str) -> bool:
    lower_trace = trace_str.lower()
    errors = (
        "sign in to confirm",
        "login required",
        "session expired",
        "needs to be authenticated",
        "cookie expired",
        "must be logged in",
        "status code 10231",
        "region locked",
    )
    return any(err in lower_trace for err in errors)


def _is_direct_http_protocol(proto: str) -> bool:
    return proto in ("https", "http")


def _select_best_muxed_format(formats: list) -> dict | None:
    """Select the best pre-muxed (video+audio) format, strongly preferring direct HTTPS MP4."""
    candidates = []
    for fmt in formats or []:
        url = fmt.get("url")
        if not url:
            continue
        ext = (fmt.get("ext") or "").lower()
        proto = (fmt.get("protocol") or "").lower()
        vcodec = fmt.get("vcodec")
        acodec = fmt.get("acodec")

        if ext == "mhtml" or proto == "mhtml" or f".{ext}" in IMAGE_EXTENSIONS:
            continue
        if ext not in ("mp4", "m4v", "mov", "webm", "mkv"):
            continue
        # Reject video-only or audio-only streams; note None means unknown (combined) e.g. Instagram video_versions
        if vcodec == "none" or acodec == "none":
            continue

        is_http = 1 if _is_direct_http_protocol(proto) else 0
        is_mp4 = 1 if ext == "mp4" else 0
        is_avc_or_unknown = 1 if (vcodec is None or str(vcodec).startswith("avc1")) else 0
        height = fmt.get("height") or 0
        tbr = fmt.get("tbr") or 0
        # Preserve higher numeric format_id tie-breaker (e.g., Instagram id=3 > id=2 > id=1)
        try:
            fid_num = int(str(fmt.get("format_id") or "0"))
        except ValueError:
            fid_num = 0
        candidates.append((is_http, is_mp4, is_avc_or_unknown, height, tbr, fid_num, fmt))

    if not candidates:
        return None
    candidates.sort(key=lambda x: x[:6], reverse=True)
    return candidates[0][6]


def _select_separate_video_audio_formats(formats: list) -> tuple[dict | None, dict | None]:
    """Select best progressive HTTPS H.264 MP4 video-only + AAC M4A audio-only pair for Android MediaMuxer."""
    video_candidates = []
    audio_candidates = []

    for fmt in formats or []:
        if not fmt.get("url"):
            continue
        vcodec = fmt.get("vcodec") or "none"
        acodec = fmt.get("acodec") or "none"
        ext = (fmt.get("ext") or "").lower()
        proto = (fmt.get("protocol") or "").lower()

        if ext == "mhtml" or proto == "mhtml" or f".{ext}" in IMAGE_EXTENSIONS:
            continue

        is_http = 1 if _is_direct_http_protocol(proto) else 0

        if vcodec != "none" and acodec == "none" and ext == "mp4":
            # Strictly prioritize direct HTTPS MP4 over m3u8_native (MPEG-TS breaks MediaMuxer)
            # and prefer H.264 (avc1) for universal Android MediaMuxer + Gallery playback.
            is_avc = 1 if str(vcodec).startswith("avc1") else 0
            height = fmt.get("height") or 0
            # Prefer <= 1080p for fast mobile download & universal hardware decode
            within_1080 = 1 if 0 < height <= 1080 else 0
            tbr = fmt.get("tbr") or 0
            video_candidates.append((is_http, is_avc, within_1080, height, tbr, fmt))
        elif acodec != "none" and vcodec == "none" and ext in ("m4a", "mp4"):
            is_aac = 1 if str(acodec).startswith("mp4a") else 0
            abr = fmt.get("abr") or fmt.get("tbr") or 0
            # Prefer non-DRC standard track slightly if equal bitrate, otherwise highest abr
            is_non_drc = 0 if "drc" in str(fmt.get("format_id") or "").lower() else 1
            audio_candidates.append((is_http, is_aac, abr, is_non_drc, fmt))

    if not video_candidates or not audio_candidates:
        return None, None

    video_candidates.sort(key=lambda x: x[:5], reverse=True)
    audio_candidates.sort(key=lambda x: x[:4], reverse=True)
    return video_candidates[0][5], audio_candidates[0][4]


def _select_video_only_format_when_muted(formats: list) -> dict | None:
    """Only used when the source media genuinely has NO audio tracks anywhere (e.g., muted GIF-MP4 loops)."""
    has_any_audio = any(
        (fmt.get("acodec") or "none") != "none"
        and (fmt.get("ext") or "").lower() != "mhtml"
        for fmt in (formats or [])
    )
    if has_any_audio:
        return None

    candidates = []
    for fmt in formats or []:
        if not fmt.get("url"):
            continue
        vcodec = fmt.get("vcodec") or "none"
        ext = (fmt.get("ext") or "").lower()
        proto = (fmt.get("protocol") or "").lower()
        if ext == "mhtml" or proto == "mhtml" or vcodec == "none" or ext not in ("mp4", "webm"):
            continue
        is_http = 1 if _is_direct_http_protocol(proto) else 0
        is_mp4 = 1 if ext == "mp4" else 0
        is_avc = 1 if str(vcodec).startswith("avc1") else 0
        height = fmt.get("height") or 0
        tbr = fmt.get("tbr") or 0
        candidates.append((is_http, is_mp4, is_avc, height, tbr, fmt))

    if not candidates:
        return None
    candidates.sort(key=lambda x: x[:5], reverse=True)
    return candidates[0][5]


def _sanitize_id(raw_id: str, fallback: str = "media") -> str:
    cleaned = re.sub(r"[^a-zA-Z0-9_\-]", "_", str(raw_id or fallback)).strip("_")
    return cleaned[:50] or fallback


def _download_format_via_ydl(ydl: yt_dlp.YoutubeDL, entry: dict, fmt: dict, filepath: str) -> bool:
    """Download an already-extracted format dict without re-running extract_info()."""
    dl_info = dict(entry)
    dl_info.update(fmt)
    # Remove playlist/formats keys that could confuse FileDownloader
    dl_info.pop("formats", None)
    dl_info.pop("entries", None)
    if os.path.exists(filepath):
        try:
            os.remove(filepath)
        except OSError:
            pass
    success = ydl.dl(filepath, dl_info)
    return bool(success) and os.path.exists(filepath) and os.path.getsize(filepath) > 0


def _extract_and_download_ytdlp_once(
    expanded_url: str,
    output_dir: str,
    ydl_opts: dict,
    video_only: bool,
) -> tuple[list[dict], bool]:
    """Run a single yt-dlp extract_info(download=False) call and download best playable video+audio.

    Returns (downloads, detected_video).
    """
    detected_video = False
    downloads: list[dict] = []

    with yt_dlp.YoutubeDL(ydl_opts) as ydl:
        info = ydl.extract_info(expanded_url, download=False)
        if not info:
            raise Exception("yt-dlp returned empty metadata")

        entries = info.get("entries")
        if entries is None:
            entries = [info]
        else:
            entries = [e for e in entries if e is not None]

        for idx, entry in enumerate(entries):
            title = entry.get("title") or info.get("title") or "QuickSave_Media"
            entry_id = _sanitize_id(entry.get("id") or f"media_{idx}")
            formats = entry.get("formats") or []

            # Single-format entry without formats list
            if not formats and entry.get("url"):
                formats = [entry]

            if entry.get("duration") or any(
                (f.get("vcodec") or "none") != "none" and (f.get("ext") or "").lower() != "mhtml"
                for f in formats
            ):
                detected_video = True

            # 1. Prefer direct pre-muxed video+audio stream (single MP4, no muxing needed)
            muxed_fmt = _select_best_muxed_format(formats)
            if muxed_fmt is not None:
                ext = (muxed_fmt.get("ext") or "mp4").lower()
                out_path = os.path.join(output_dir, f"{entry_id}_{idx}.{ext}")
                if _download_format_via_ydl(ydl, entry, muxed_fmt, out_path):
                    if is_valid_video_file(out_path):
                        downloads.append({
                            "filepath": out_path,
                            "title": title,
                            "media_type": "video",
                        })
                        continue
                    elif os.path.exists(out_path):
                        os.remove(out_path)

            # 2. Otherwise download best separate HTTPS H.264 MP4 + AAC M4A for on-device MediaMuxer
            vid_fmt, aud_fmt = _select_separate_video_audio_formats(formats)
            if vid_fmt is not None and aud_fmt is not None:
                v_ext = (vid_fmt.get("ext") or "mp4").lower()
                a_ext = (aud_fmt.get("ext") or "m4a").lower()
                v_path = os.path.join(output_dir, f"{entry_id}_{idx}_video.{v_ext}")
                a_path = os.path.join(output_dir, f"{entry_id}_{idx}_audio.{a_ext}")

                v_ok = _download_format_via_ydl(ydl, entry, vid_fmt, v_path) and is_valid_video_file(v_path)
                a_ok = v_ok and _download_format_via_ydl(ydl, entry, aud_fmt, a_path) and is_valid_audio_file(a_path)

                if v_ok and a_ok:
                    downloads.append({
                        "video_path": v_path,
                        "audio_path": a_path,
                        "title": title,
                        "media_type": "video",
                    })
                    continue

                # Clean up any partial files
                for tmp_p in (v_path, a_path):
                    if os.path.exists(tmp_p):
                        try:
                            os.remove(tmp_p)
                        except OSError:
                            pass

            # 3. Only if the video truly has NO audio track (e.g. muted loop), download progressive video-only
            muted_fmt = _select_video_only_format_when_muted(formats)
            if muted_fmt is not None:
                ext = (muted_fmt.get("ext") or "mp4").lower()
                out_path = os.path.join(output_dir, f"{entry_id}_{idx}.{ext}")
                if _download_format_via_ydl(ydl, entry, muted_fmt, out_path):
                    if is_valid_video_file(out_path):
                        downloads.append({
                            "filepath": out_path,
                            "title": title,
                            "media_type": "video",
                        })
                        continue
                    elif os.path.exists(out_path):
                        os.remove(out_path)

    if not downloads:
        raise Exception("yt-dlp found no playable video+audio stream")

    return downloads, detected_video


def _download_with_ytdlp(
    expanded_url: str,
    output_dir: str,
    base_opts: dict,
    video_only: bool = False,
) -> tuple[list[dict], bool]:
    """Extract and download via yt-dlp with clean client fallback for YouTube (no JS runtime on Android)."""
    profiles = [base_opts]
    if is_youtube_url(expanded_url):
        # Android/Chaquopy has no Deno/Node JS runtime. If default client hits bot-check or SABR,
        # retry once with android_vr which serves direct pre-muxed H.264+AAC MP4.
        vr_opts = dict(base_opts)
        vr_args = dict(base_opts.get("extractor_args") or {})
        vr_args["youtube"] = {"player_client": ["android_vr"]}
        vr_opts["extractor_args"] = vr_args
        profiles.append(vr_opts)

    last_err: Exception | None = None
    any_detected_video = False

    for opts in profiles:
        try:
            downloads, detected_video = _extract_and_download_ytdlp_once(
                expanded_url, output_dir, opts, video_only=video_only
            )
            any_detected_video = any_detected_video or detected_video
            if downloads:
                return downloads, any_detected_video
        except Exception as err:
            last_err = err
            continue

    if last_err is not None:
        raise last_err
    raise Exception("yt-dlp could not extract a playable video stream")


def extract_instagram_images(url: str, output_dir: str) -> str:
    """Extract images from Instagram photo/carousel /p/ posts ONLY.

    Strictly refuses /reel/, /reels/, /tv/, or any video URL so thumbnails are never saved as videos.
    """
    if is_explicit_video_url(url):
        raise Exception("Refusing to download thumbnail image for an Instagram video/reel URL")

    session = requests.Session()
    session.headers.update(BROWSER_HEADERS)

    # Strictly match /p/ photo posts ONLY — never /reel/
    match = re.search(r"instagram\.com/p/([^/?#]+)", url, re.IGNORECASE)
    if not match:
        raise Exception("Not an Instagram /p/ image post URL")

    shortcode = match.group(1)
    post_url = f"https://www.instagram.com/p/{shortcode}/"

    oembed_url = f"https://www.instagram.com/api/v1/oembed/?url={urllib.parse.quote(post_url)}&maxwidth=1080"
    oembed_resp = session.get(oembed_url, timeout=10)
    if oembed_resp.status_code != 200:
        raise Exception(f"Instagram oEmbed API returned {oembed_resp.status_code}")

    oembed_data = oembed_resp.json()
    # If oEmbed indicates a video post, refuse to download its thumbnail!
    if str(oembed_data.get("type", "")).lower() == "video":
        raise Exception("Instagram /p/ post is a video; refusing to save thumbnail image")

    thumbnail_url = oembed_data.get("thumbnail_url", "")
    if not thumbnail_url or is_instagram_logo(thumbnail_url):
        raise Exception("Instagram oEmbed returned no valid image")

    high_res_url = re.sub(r"_p\d+x\d+", "", thumbnail_url)
    high_res_url = re.sub(r"_s\d+x\d+", "", high_res_url)
    media_urls = [high_res_url] + ([thumbnail_url] if thumbnail_url != high_res_url else [])

    downloads = []
    title_base = oembed_data.get("title", f"QuickSave_Instagram_{shortcode}")
    title_base = re.sub(r"[^a-zA-Z0-9_\- ]", "", title_base).strip()[:50] or f"Instagram_{shortcode}"

    for idx, media_url in enumerate(media_urls):
        try:
            resp = session.get(media_url, stream=True, timeout=15)
            if resp.status_code >= 400:
                resp.close()
                continue
            content_type = resp.headers.get("Content-Type", "").lower()
            if not content_type.startswith("image/"):
                resp.close()
                continue

            ext = "png" if "png" in content_type else ("webp" if "webp" in content_type else "jpg")
            filepath = os.path.join(output_dir, f"instagram_{shortcode}_{idx + 1}.{ext}")

            total_bytes = 0
            with open(filepath, "wb") as f:
                for chunk in resp.iter_content(chunk_size=8192):
                    if chunk:
                        f.write(chunk)
                        total_bytes += len(chunk)
            resp.close()

            if is_valid_image_file(filepath) and total_bytes > 20_000:
                downloads.append({"filepath": filepath, "title": title_base, "media_type": "image"})
                break
            elif os.path.exists(filepath):
                os.remove(filepath)
        except Exception:
            continue

    if not downloads:
        raise Exception(f"Failed to download Instagram image for {shortcode}")

    return json.dumps({"downloads": downloads})


def scrape_fallback_media(url: str, output_dir: str, video_only: bool = False) -> str:
    """Fallback HTML video/media scraper when primary extractors fail.

    When video_only=True, NEVER scrapes or downloads images/thumbnails (og:image, poster, etc.)
    and strictly rejects image/* or text/html HTTP responses.
    """
    session = requests.Session()
    session.headers.update(BROWSER_HEADERS)

    resp = session.get(url, allow_redirects=True, timeout=15)
    if resp.status_code >= 400:
        raise Exception(f"HTTP {resp.status_code} while fetching {url}")
    html = resp.text
    final_url = resp.url

    media_urls: list[str] = []

    # 1. OpenGraph video tags (explicit stream tags only — never og:image or poster)
    og_videos = re.findall(
        r'<meta[^>]+(?:property|name)=["\'](?:og:video|og:video:url|og:video:secure_url|twitter:player:stream)["\'][^>]+content=["\']([^"\']+)["\']',
        html,
        re.IGNORECASE,
    )
    for v in og_videos:
        v_clean = v.replace("&amp;", "&")
        if v_clean not in media_urls:
            media_urls.append(v_clean)

    # 2. <video src="..."> and <source src="..."> tags (never poster=...)
    html_videos = re.findall(r'<(?:video|source)[^>]+src=["\']([^"\']+)["\']', html, re.IGNORECASE)
    for v in html_videos:
        v_clean = v.replace("&amp;", "&")
        if v_clean not in media_urls:
            media_urls.append(v_clean)

    # 3. LinkedIn video/image metadata lookup
    if "linkedin.com" in url.lower() or "lnkd.in" in url.lower() or "linkedin.com" in final_url.lower():
        try:
            micro_resp = session.get(f"https://api.microlink.io/?url={urllib.parse.quote(url)}", timeout=10)
            if micro_resp.status_code == 200:
                data = micro_resp.json().get("data", {})
                vid_data = data.get("video", {})
                if isinstance(vid_data, dict) and vid_data.get("url"):
                    v_url = vid_data["url"]
                    if v_url not in media_urls:
                        media_urls.insert(0, v_url)
                if not video_only:
                    img_data = data.get("image", {})
                    if isinstance(img_data, dict) and img_data.get("url"):
                        m_url = img_data["url"]
                        if m_url not in media_urls and not m_url.endswith(".ico"):
                            media_urls.append(m_url)
        except Exception:
            pass

    # Only inspect image tags when the URL is NOT a video post
    if not video_only:
        og_images = re.findall(
            r'<meta[^>]+(?:property|name)=["\'](?:og:image|og:image:secure_url|twitter:image)["\'][^>]+content=["\']([^"\']+)["\']',
            html,
            re.IGNORECASE,
        )
        for img in og_images:
            img_clean = img.replace("&amp;", "&")
            if img_clean not in media_urls and not img_clean.endswith(".ico") and "logo" not in img_clean.lower():
                media_urls.append(img_clean)

        if "instagram.com" in url.lower() or "instagram.com" in final_url.lower():
            match = re.search(r"instagram\.com/p/([^/?#]+)", url, re.IGNORECASE) or re.search(
                r"instagram\.com/p/([^/?#]+)", final_url, re.IGNORECASE
            )
            if match:
                shortcode = match.group(1)
                embed_url = f"https://www.instagram.com/p/{shortcode}/embed/captioned/"
                e_resp = session.get(embed_url, timeout=10)
                if "<video" not in e_resp.text.lower():
                    e_imgs = re.findall(r'<img[^>]+src=["\']([^"\']+)["\']', e_resp.text)
                    for e_img in e_imgs:
                        e_clean = e_img.replace("&amp;", "&")
                        if ("scontent" in e_clean or "cdninstagram" in e_clean) and e_clean not in media_urls:
                            media_urls.append(e_clean)

    if not media_urls:
        raise Exception(
            f"Video extraction failed: no playable {'video stream' if video_only else 'media'} found on {final_url}"
        )

    downloads = []
    base_id = _sanitize_id(final_url.rstrip("/").split("/")[-1] or "media")

    for idx, media_url in enumerate(media_urls):
        try:
            dl_resp = session.get(media_url, allow_redirects=True, stream=True, timeout=15)
            if dl_resp.status_code >= 400:
                dl_resp.close()
                continue
            content_type = dl_resp.headers.get("Content-Type", "").lower()

            # Strictly reject HTML, text, JSON, and XML payloads
            if any(bad in content_type for bad in ("text/html", "text/plain", "application/json", "application/xml")):
                dl_resp.close()
                continue
            # Strictly reject image/* payloads when expecting video
            if video_only and content_type.startswith("image/"):
                dl_resp.close()
                continue
            if not (
                content_type.startswith("video/")
                or content_type.startswith("image/")
                or "octet-stream" in content_type
            ):
                dl_resp.close()
                continue

            if content_type.startswith("video/"):
                ext = "webm" if "webm" in content_type else "mp4"
                media_type = "video"
            elif content_type.startswith("image/"):
                ext = "png" if "png" in content_type else ("webp" if "webp" in content_type else "jpg")
                media_type = "image"
            else:
                parsed_path = urllib.parse.urlparse(media_url).path
                ext_match = re.search(r"\.(mp4|m4v|webm|mov|jpg|jpeg|png|webp|gif)$", parsed_path, re.IGNORECASE)
                ext = ext_match.group(1).lower() if ext_match else ("mp4" if video_only else "jpg")
                media_type = "video" if f".{ext}" in VIDEO_EXTENSIONS else "image"

            if video_only and (media_type != "video" or f".{ext}" in IMAGE_EXTENSIONS):
                dl_resp.close()
                continue

            filename = f"{base_id}_{idx + 1}.{ext}" if len(media_urls) > 1 else f"{base_id}.{ext}"
            filepath = os.path.join(output_dir, filename)

            with open(filepath, "wb") as f:
                for chunk in dl_resp.iter_content(chunk_size=8192):
                    if chunk:
                        f.write(chunk)
            dl_resp.close()

            if media_type == "video":
                if is_valid_video_file(filepath):
                    downloads.append({"filepath": filepath, "title": f"QuickSave_{base_id}", "media_type": "video"})
                    break
                elif os.path.exists(filepath):
                    os.remove(filepath)
            else:
                if is_valid_image_file(filepath):
                    downloads.append({"filepath": filepath, "title": f"QuickSave_{base_id}", "media_type": "image"})
                elif os.path.exists(filepath):
                    os.remove(filepath)
        except Exception:
            continue

    if not downloads:
        raise Exception(
            f"Video extraction failed: no valid {'video stream' if video_only else 'media'} downloaded from {final_url}"
        )

    return json.dumps({"downloads": downloads})


def download_video(url: str, output_dir: str, files_dir: str = "") -> str:
    """End-to-end media downloader. Never silently falls back to saving a thumbnail for video URLs."""
    expanded_url = normalize_and_expand_url(url)
    video_only = is_explicit_video_url(expanded_url) or is_explicit_video_url(url)

    cookies_file = os.path.join(files_dir, "cookies.txt") if files_dir else ""
    has_cookies = bool(cookies_file and os.path.exists(cookies_file))

    # NOTE: Do NOT set 'http_headers': BROWSER_HEADERS here — overriding yt-dlp's native
    # per-client User-Agent/Accept headers breaks YouTube Innertube extraction.
    ydl_opts = {
        "outtmpl": os.path.join(output_dir, "%(id).60s.%(ext)s"),
        "quiet": True,
        "no_warnings": True,
        "nocheckcertificate": True,
        "no_part": True,
        "retries": 10,
        "fragment_retries": 10,
        "socket_timeout": 30,
        "extractor_retries": 3,
        "restrictfilenames": True,
        "windowsfilenames": True,
        "extractor_args": {
            "facebook": {"api_version": "v18.0"},
        },
    }
    if has_cookies:
        ydl_opts["cookiefile"] = cookies_file

    yt_trace = ""
    gal_trace = ""
    detected_video = False

    # Tier 1: yt-dlp (single metadata extraction -> direct pre-muxed MP4 or HTTPS H.264+AAC for MediaMuxer)
    try:
        downloads, detected_video = _download_with_ytdlp(
            expanded_url, output_dir, ydl_opts, video_only=video_only
        )
        if downloads:
            return json.dumps({"downloads": downloads})
    except Exception:
        yt_trace = traceback.format_exc()

    # If yt-dlp identified video content, forbid all image/thumbnail fallbacks
    effective_video_only = video_only or detected_video

    # Tier 2: gallery-dl (useful for photo/carousel posts or platforms supported by gallery-dl)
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
            for fname in sorted(new_files):
                filepath = os.path.join(output_dir, fname)
                ext = os.path.splitext(fname)[1].lower()
                if effective_video_only:
                    if ext in IMAGE_EXTENSIONS or not is_valid_video_file(filepath):
                        if os.path.exists(filepath):
                            os.remove(filepath)
                        continue
                    downloads.append({
                        "filepath": filepath,
                        "title": os.path.splitext(fname)[0],
                        "media_type": "video",
                    })
                else:
                    if ext in VIDEO_EXTENSIONS and is_valid_video_file(filepath):
                        downloads.append({
                            "filepath": filepath,
                            "title": os.path.splitext(fname)[0],
                            "media_type": "video",
                        })
                    elif ext in IMAGE_EXTENSIONS and is_valid_image_file(filepath):
                        downloads.append({
                            "filepath": filepath,
                            "title": os.path.splitext(fname)[0],
                            "media_type": "image",
                        })
                    elif os.path.exists(filepath):
                        os.remove(filepath)
            if downloads:
                return json.dumps({"downloads": downloads})
    except Exception:
        gal_trace = traceback.format_exc()

    # Tier 3: Instagram photo-only (/p/) oEmbed extractor — NEVER runs for /reel/ or video posts
    ig_trace = ""
    is_instagram = "instagram.com" in expanded_url.lower() or "instagr.am" in expanded_url.lower()
    if is_instagram and not effective_video_only:
        try:
            return extract_instagram_images(expanded_url, output_dir)
        except Exception:
            ig_trace = traceback.format_exc()

    # Tier 4: Direct HTML video/media scraper — strictly refuses thumbnails/images when effective_video_only
    try:
        return scrape_fallback_media(expanded_url, output_dir, video_only=effective_video_only)
    except Exception:
        scrape_trace = traceback.format_exc()

        all_traces = f"yt-dlp error:\n{yt_trace}\n\ngallery-dl error:\n{gal_trace}"
        if ig_trace:
            all_traces += f"\n\nInstagram oEmbed error:\n{ig_trace}"
        all_traces += f"\n\nScraper error:\n{scrape_trace}"
        safe_msg = all_traces.replace(cookies_file, "<COOKIES_FILE>") if has_cookies else all_traces

        if effective_video_only:
            if is_cookie_expired(safe_msg):
                raise Exception(
                    "Video extraction requires sign-in or was rate-limited by the platform (thumbnail fallback disabled)."
                )
            raise Exception(
                "Could not extract a playable video stream for this link (thumbnail fallback disabled). "
                + safe_msg[:300]
            )
        raise Exception(safe_msg)
