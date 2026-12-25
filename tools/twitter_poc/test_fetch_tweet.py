#!/usr/bin/env python3
"""Unit tests for the standalone Twitter/X extraction PoC."""

from __future__ import annotations

import struct
import unittest

from fetch_tweet import (
    TweetRef,
    compute_syndication_token,
    extract_tweet_ref,
    parse_fxtwitter_payload,
    parse_syndication_payload,
    parse_vxtwitter_payload,
    probe_image_dimensions,
    to_orig_twimg_url,
)


class TwitterPocTests(unittest.TestCase):
    def test_extract_tweet_ref_from_share_sheet_text(self) -> None:
        raw = "Amazing artwork! https://x.com/MikaPikaZo/status/1842123456789012345?s=20&t=AbCdEf"
        ref = extract_tweet_ref(raw, resolve_tco=False)
        self.assertIsNotNone(ref)
        assert ref is not None
        self.assertEqual(ref.tweet_id, "1842123456789012345")
        self.assertEqual(ref.username, "MikaPikaZo")
        self.assertEqual(ref.canonical_url, "https://x.com/MikaPikaZo/status/1842123456789012345")

    def test_extract_tweet_ref_from_i_web_and_mirrors(self) -> None:
        ref_i = extract_tweet_ref("https://twitter.com/i/web/status/1234567890", resolve_tco=False)
        self.assertIsNotNone(ref_i)
        assert ref_i is not None
        self.assertIsNone(ref_i.username)
        self.assertEqual(ref_i.canonical_url, "https://x.com/i/status/1234567890")

        ref_fx = extract_tweet_ref("https://fixupx.com/some_artist/status/999888777", resolve_tco=False)
        self.assertIsNotNone(ref_fx)
        assert ref_fx is not None
        self.assertEqual(ref_fx.username, "some_artist")
        self.assertEqual(ref_fx.tweet_id, "999888777")

    def test_to_orig_twimg_url(self) -> None:
        url1, ext1 = to_orig_twimg_url("https://pbs.twimg.com/media/Fabc123.png?name=large")
        self.assertEqual(url1, "https://pbs.twimg.com/media/Fabc123?format=png&name=orig")
        self.assertEqual(ext1, "png")

        url2, ext2 = to_orig_twimg_url("https://pbs.twimg.com/media/Gxyz999?format=jpg&name=900x900")
        self.assertEqual(url2, "https://pbs.twimg.com/media/Gxyz999?format=jpg&name=orig")
        self.assertEqual(ext2, "jpg")

    def test_compute_syndication_token_is_alphanumeric(self) -> None:
        tok = compute_syndication_token("1842123456789012345")
        self.assertTrue(len(tok) >= 5)
        self.assertTrue(tok.isalnum())
        self.assertNotIn("0", tok)

    def test_parse_fxtwitter_multi_image(self) -> None:
        ref = TweetRef("12345", "artist_one", "https://x.com/artist_one/status/12345")
        payload = {
            "code": 200,
            "message": "OK",
            "tweet": {
                "id": "12345",
                "text": "Commission done!",
                "possibly_sensitive": False,
                "author": {"screen_name": "Artist_One", "name": "Artist One"},
                "media": {
                    "photos": [
                        {"url": "https://pbs.twimg.com/media/AAA.png", "width": 1200, "height": 1600, "altText": "front"},
                        {"url": "https://pbs.twimg.com/media/BBB.jpg", "width": 1000, "height": 1000},
                    ]
                },
            },
        }
        res = parse_fxtwitter_payload(ref, 200, payload, None)
        self.assertEqual(res.status, "ok")
        self.assertEqual(res.canonical_source_url, "https://x.com/Artist_One/status/12345")
        self.assertEqual(res.suggested_tags, ["artist:artist_one"])
        self.assertEqual(len(res.images), 2)
        self.assertEqual(res.images[0].orig_url, "https://pbs.twimg.com/media/AAA?format=png&name=orig")
        self.assertEqual(res.images[0].alt_text, "front")
        self.assertEqual(res.images[1].ext, "jpg")

    def test_parse_vxtwitter_filters_videos(self) -> None:
        ref = TweetRef("555", "maker", "https://x.com/maker/status/555")
        payload = {
            "tweetID": "555",
            "user_screen_name": "maker",
            "text": "Clip + still https://t.co/AbCdEf123",
            "media_extended": [
                {"type": "video", "url": "https://video.twimg.com/x.mp4"},
                {"type": "image", "url": "https://pbs.twimg.com/media/CCC.jpg", "size": {"width": 800, "height": 600}},
            ],
        }
        res = parse_vxtwitter_payload(ref, 200, payload, None)
        self.assertEqual(res.status, "ok")
        self.assertEqual(res.note, "Clip + still")
        self.assertTrue(res.has_video_or_gif)
        self.assertEqual(len(res.images), 1)
        self.assertEqual(res.images[0].width, 800)

    def test_parse_syndication_tombstone_needs_auth(self) -> None:
        ref = TweetRef("777", "nsfw_artist", "https://x.com/nsfw_artist/status/777")
        payload = {
            "__typename": "TweetTombstone",
            "tombstone": {
                "text": {"text": "Age-restricted adult content. This content might not be appropriate for people under 18 years old."}
            },
        }
        res = parse_syndication_payload(ref, 200, payload, None)
        self.assertEqual(res.status, "needs_auth")
        self.assertIn("Age-restricted", res.error or "")

    def test_parse_syndication_empty_object(self) -> None:
        ref = TweetRef("778", None, "https://x.com/i/status/778")
        res = parse_syndication_payload(ref, 200, {}, None)
        self.assertEqual(res.status, "not_found")

    def test_probe_png_and_jpeg_dimensions(self) -> None:
        fake_png = b"\x89PNG\r\n\x1a\n" + struct.pack(">I", 13) + b"IHDR" + struct.pack(">II", 1920, 1080)
        self.assertEqual(probe_image_dimensions(fake_png), (1920, 1080))

        # Minimal JPEG with SOF0 segment: height=720, width=1280
        sof0_payload = b"\x08" + struct.pack(">HH", 720, 1280) + b"\x01"
        fake_jpg = b"\xff\xd8\xff\xc0" + struct.pack(">H", len(sof0_payload) + 2) + sof0_payload + b"\xff\xd9"
        self.assertEqual(probe_image_dimensions(fake_jpg), (1280, 720))


if __name__ == "__main__":
    unittest.main()
