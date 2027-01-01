import json
import os
import sys
import tempfile
import unittest
from unittest import mock

# Load app/src/main/python/downloader.py directly
REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
sys.path.insert(0, os.path.join(REPO_ROOT, "app", "src", "main", "python"))

import downloader  # noqa: E402

YT_SHORT_URL = "https://youtube.com/shorts/lKfkc7O8qmQ?si=P64gI-Sbl5JgIS16"
IG_REEL_URL = "https://www.instagram.com/reel/DhQArU5gcGV/?evlk=eDlnODM3ZDhiemJr"


def _make_fake_mp4_bytes(size: int = 20_000) -> bytes:
    header = b"\x00\x00\x00\x18ftypisom\x00\x00\x02\x00isomiso2avc1mp41"
    return header + (b"\x00" * max(0, size - len(header)))


class DownloaderUnitTests(unittest.TestCase):
    def test_url_normalization_preserves_shorts_and_reel_query_params(self):
        with mock.patch.object(downloader.requests, "Session") as mock_session:
            self.assertEqual(downloader.normalize_and_expand_url(YT_SHORT_URL), YT_SHORT_URL)
            self.assertEqual(downloader.normalize_and_expand_url(IG_REEL_URL), IG_REEL_URL)
            mock_session.assert_not_called()

    def test_url_normalization_unwraps_youtube_consent_wrapper(self):
        wrapped = (
            "https://consent.youtube.com/m?continue="
            "https%3A%2F%2Fwww.youtube.com%2Fshorts%2FlKfkc7O8qmQ%3Fsi%3DP64gI-Sbl5JgIS16&gl=NG"
        )
        self.assertEqual(
            downloader.normalize_and_expand_url(wrapped),
            "https://www.youtube.com/shorts/lKfkc7O8qmQ?si=P64gI-Sbl5JgIS16",
        )

    def test_explicit_video_url_classification(self):
        self.assertTrue(downloader.is_explicit_video_url(YT_SHORT_URL))
        self.assertTrue(downloader.is_explicit_video_url(IG_REEL_URL))
        self.assertTrue(downloader.is_explicit_video_url("https://www.tiktok.com/@a/video/123"))
        self.assertFalse(downloader.is_explicit_video_url("https://www.instagram.com/p/DecyhUzDj7Q/"))
        self.assertFalse(downloader.is_explicit_video_url("https://www.tiktok.com/@a/photo/123"))

    def test_select_separate_formats_prefers_https_avc1_over_m3u8_and_skips_storyboards(self):
        formats = [
            {"format_id": "sb0", "ext": "mhtml", "protocol": "mhtml", "vcodec": "none", "acodec": "none", "url": "https://example.com/sb0"},
            {"format_id": "270", "ext": "mp4", "protocol": "m3u8_native", "vcodec": "avc1.640028", "acodec": "none", "height": 1080, "tbr": 2273, "url": "https://example.com/270.m3u8"},
            {"format_id": "137", "ext": "mp4", "protocol": "https", "vcodec": "avc1.640028", "acodec": "none", "height": 1080, "tbr": 1806, "url": "https://example.com/137.mp4"},
            {"format_id": "140-drc", "ext": "m4a", "protocol": "https", "vcodec": "none", "acodec": "mp4a.40.2", "abr": 129.8, "url": "https://example.com/140drc.m4a"},
            {"format_id": "140", "ext": "m4a", "protocol": "https", "vcodec": "none", "acodec": "mp4a.40.2", "abr": 129.8, "url": "https://example.com/140.m4a"},
        ]
        vid, aud = downloader._select_separate_video_audio_formats(formats)
        self.assertIsNotNone(vid)
        self.assertIsNotNone(aud)
        self.assertEqual(vid["format_id"], "137")
        self.assertEqual(aud["format_id"], "140")

    def test_select_best_muxed_format_picks_highest_instagram_mp4(self):
        formats = [
            {"format_id": "dash-a", "ext": "m4a", "protocol": "https", "vcodec": "none", "acodec": "mp4a.40.5", "url": "https://example.com/a"},
            {"format_id": "1", "ext": "mp4", "protocol": "https", "vcodec": None, "acodec": None, "url": "https://example.com/1.mp4"},
            {"format_id": "3", "ext": "mp4", "protocol": "https", "vcodec": None, "acodec": None, "url": "https://example.com/3.mp4"},
            {"format_id": "dash-v", "ext": "mp4", "protocol": "https", "vcodec": "avc1.64001f", "acodec": "none", "url": "https://example.com/v"},
        ]
        best = downloader._select_best_muxed_format(formats)
        self.assertIsNotNone(best)
        self.assertEqual(best["format_id"], "3")

    def test_file_signature_validation_rejects_images_and_html(self):
        with tempfile.TemporaryDirectory() as tmp:
            jpg = os.path.join(tmp, "thumb.mp4")
            with open(jpg, "wb") as f:
                f.write(b"\xff\xd8\xff\xe0" + b"\x00" * 30_000)
            self.assertFalse(downloader.is_valid_video_file(jpg))

            html = os.path.join(tmp, "page.mp4")
            with open(html, "wb") as f:
                f.write(b"<!DOCTYPE html><html><body>login</body></html>" + b" " * 20_000)
            self.assertFalse(downloader.is_valid_video_file(html))

            mp4 = os.path.join(tmp, "video.mp4")
            with open(mp4, "wb") as f:
                f.write(_make_fake_mp4_bytes())
            self.assertTrue(downloader.is_valid_video_file(mp4))

    def test_failed_video_extraction_raises_error_instead_of_saving_thumbnail(self):
        """Even when HTML has og:image and oEmbed has thumbnail_url, video URLs must fail explicitly."""
        fake_html = (
            '<html><head>'
            '<meta property="og:image" content="https://cdn.example.com/thumb.jpg" />'
            '<meta name="twitter:image" content="https://cdn.example.com/poster.jpg" />'
            '</head><body><img src="https://scontent.cdninstagram.com/thumb.jpg"/></body></html>'
        )
        fake_resp = mock.MagicMock()
        fake_resp.status_code = 200
        fake_resp.text = fake_html
        fake_resp.url = IG_REEL_URL

        with tempfile.TemporaryDirectory() as tmp:
            with (
                mock.patch.object(downloader, "_download_with_ytdlp", side_effect=Exception("simulated extraction failure")),
                mock.patch("gallery_dl.job.DownloadJob", side_effect=Exception("simulated gallery-dl failure")),
                mock.patch.object(downloader.requests.Session, "get", return_value=fake_resp),
            ):
                for video_url in (YT_SHORT_URL, IG_REEL_URL):
                    with self.assertRaises(Exception) as ctx:
                        downloader.download_video(video_url, tmp)
                    self.assertIn("thumbnail fallback disabled", str(ctx.exception).lower())
                    self.assertEqual(os.listdir(tmp), [], f"No thumbnail file should be saved for {video_url}")

    def test_scraper_video_only_rejects_image_content_type_and_accepts_mp4(self):
        html = (
            '<html><head>'
            '<meta property="og:video" content="https://cdn.example.com/fake_img.mp4" />'
            '<meta property="og:video:secure_url" content="https://cdn.example.com/real_vid.mp4" />'
            '<meta property="og:image" content="https://cdn.example.com/thumb.jpg" />'
            '</head></html>'
        )

        def fake_get(url, **kwargs):
            r = mock.MagicMock()
            r.status_code = 200
            r.url = url
            if url == YT_SHORT_URL:
                r.text = html
                r.headers = {"Content-Type": "text/html"}
            elif "fake_img" in url:
                r.headers = {"Content-Type": "image/jpeg"}
                r.iter_content = lambda chunk_size=8192: [b"\xff\xd8\xff\xe0" + b"\x00" * 30_000]
            elif "real_vid" in url:
                r.headers = {"Content-Type": "video/mp4"}
                r.iter_content = lambda chunk_size=8192: [_make_fake_mp4_bytes(25_000)]
            return r

        with tempfile.TemporaryDirectory() as tmp:
            with mock.patch.object(downloader.requests.Session, "get", side_effect=fake_get):
                result = json.loads(downloader.scrape_fallback_media(YT_SHORT_URL, tmp, video_only=True))
                self.assertEqual(len(result["downloads"]), 1)
                fp = result["downloads"][0]["filepath"]
                self.assertTrue(fp.endswith(".mp4"))
                self.assertTrue(downloader.is_valid_video_file(fp))


class LiveReproIntegrationTests(unittest.TestCase):
    def test_live_instagram_reel_downloads_valid_mp4(self):
        with tempfile.TemporaryDirectory() as tmp:
            result = json.loads(downloader.download_video(IG_REEL_URL, tmp))
            downloads = result.get("downloads", [])
            self.assertGreaterEqual(len(downloads), 1)
            item = downloads[0]
            self.assertEqual(item.get("media_type"), "video")
            if "filepath" in item:
                fp = item["filepath"]
                self.assertTrue(downloader.is_valid_video_file(fp))
                self.assertGreater(os.path.getsize(fp), 100_000)
                with open(fp, "rb") as f:
                    data = f.read()
                self.assertIn(b"ftyp", data[:32])
                self.assertIn(b"avc1", data)
                self.assertIn(b"mp4a", data)
            else:
                self.assertTrue(downloader.is_valid_video_file(item["video_path"]))
                self.assertTrue(downloader.is_valid_audio_file(item["audio_path"]))

    def test_live_youtube_short_downloads_valid_video(self):
        with tempfile.TemporaryDirectory() as tmp:
            try:
                result = json.loads(downloader.download_video(YT_SHORT_URL, tmp))
            except Exception as e:
                if "sign-in or was rate-limited" in str(e).lower():
                    # Verify no thumbnail was silently saved even if IP was temporarily rate-limited
                    self.assertEqual(os.listdir(tmp), [])
                    self.skipTest(f"YouTube IP temporarily rate-limited during test burst: {e}")
                raise
            downloads = result.get("downloads", [])
            self.assertGreaterEqual(len(downloads), 1)
            item = downloads[0]
            self.assertEqual(item.get("media_type"), "video")
            if "filepath" in item:
                fp = item["filepath"]
                self.assertTrue(downloader.is_valid_video_file(fp))
                self.assertGreater(os.path.getsize(fp), 100_000)
            else:
                self.assertTrue(downloader.is_valid_video_file(item["video_path"]))
                self.assertTrue(downloader.is_valid_audio_file(item["audio_path"]))
                self.assertGreater(os.path.getsize(item["video_path"]), 100_000)


if __name__ == "__main__":
    unittest.main(verbosity=2)
