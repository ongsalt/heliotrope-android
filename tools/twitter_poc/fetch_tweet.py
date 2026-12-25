#!/usr/bin/env python3
"""Standalone PoC for extracting images and booru metadata from Twitter/X share links.

Zero external dependencies (Python 3 stdlib only).

Tests three unauthenticated public extraction backends:
  1. fxtwitter   (https://api.fxtwitter.com/<user>/status/<id>)
  2. vxtwitter   (https://api.vxtwitter.com/<user>/status/<id>)
  3. syndication (https://cdn.syndication.twimg.com/tweet-result?id=<id>&token=<token>)

Also cleanly diagnoses tweets that require authenticated WebView/local fallback
(e.g. age-restricted/NSFW or protected accounts).
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
import re
import struct
import sys
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any

USER_AGENT = "HeliotropeTwitterPoC/0.1 (+https://github.com/local/heliotrope)"
REQUEST_TIMEOUT_SECS = 15

# Matches Twitter/X status URLs including mobile/fixup mirrors.
TWEET_URL_RE = re.compile(
    r"https?://(?:(?:www|mobile|m)\.)?"
    r"(?:twitter\.com|x\.com|fxtwitter\.com|fixupx\.com|vxtwitter\.com|fixvx\.com|twittpr\.com)"
    r"/(?:(?P<user>[A-Za-z0-9_]{1,30})|i/web)/status(?:es)?/(?P<id>\d+)",
    re.IGNORECASE,
)

# Matches t.co short links that might appear in Share Sheet text.
TCO_URL_RE = re.compile(r"https?://t\.co/[A-Za-z0-9]+", re.IGNORECASE)


@dataclass
class TweetRef:
    tweet_id: str
    username: str | None
    raw_url: str

    @property
    def canonical_url(self) -> str:
        user = self.username or "i"
        return f"https://x.com/{user}/status/{self.tweet_id}"


@dataclass
class ExtractedImage:
    index: int
    url: str
    orig_url: str
    ext: str
    width: int | None = None
    height: int | None = None
    alt_text: str | None = None
    sha256: str | None = None
    file_size: int | None = None
    saved_path: str | None = None


@dataclass
class ProviderResult:
    provider: str
    status: str  # ok | no_images | needs_auth | not_found | rate_limited | error
    http_status: int | None = None
    error: str | None = None
    tweet_id: str | None = None
    author_handle: str | None = None
    author_name: str | None = None
    canonical_source_url: str | None = None
    note: str | None = None
    possibly_sensitive: bool | None = None
    has_video_or_gif: bool = False
    suggested_tags: list[str] = field(default_factory=list)
    images: list[ExtractedImage] = field(default_factory=list)


def extract_tweet_ref(text_or_url: str, resolve_tco: bool = True) -> TweetRef | None:
    """Extract a TweetRef from a raw URL or Android Share Sheet text blob."""
    m = TWEET_URL_RE.search(text_or_url)
    if m:
        user = m.group("user")
        if user and user.lower() == "i":
            user = None
        return TweetRef(tweet_id=m.group("id"), username=user, raw_url=m.group(0))

    if resolve_tco:
        tco = TCO_URL_RE.search(text_or_url)
        if tco:
            resolved = _resolve_redirect(tco.group(0))
            if resolved:
                return extract_tweet_ref(resolved, resolve_tco=False)
    return None


def _resolve_redirect(url: str) -> str | None:
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT}, method="HEAD")
    try:
        with urllib.request.urlopen(req, timeout=REQUEST_TIMEOUT_SECS) as resp:
            return resp.geturl()
    except urllib.error.URLError:
        return None


def to_orig_twimg_url(url: str) -> tuple[str, str]:
    """Rewrite a pbs.twimg.com media URL to request original full resolution (`name=orig`).

    Returns `(orig_url, extension)`.
    """
    parsed = urllib.parse.urlsplit(url)
    ext = "jpg"

    if parsed.netloc.lower() == "pbs.twimg.com" and "/media/" in parsed.path:
        path = parsed.path
        query = urllib.parse.parse_qs(parsed.query, keep_blank_values=False)

        # Path may end with .jpg / .png / .webp or have ?format=png&name=large
        ext_match = re.search(r"\.([a-zA-Z0-9]+)$", path)
        if ext_match:
            ext = ext_match.group(1).lower()
            path = path[: ext_match.start()]
        elif "format" in query and query["format"]:
            ext = query["format"][0].lower()

        if ext == "jpeg":
            ext = "jpg"

        new_query = urllib.parse.urlencode({"format": ext, "name": "orig"})
        return urllib.parse.urlunsplit((parsed.scheme, parsed.netloc, path, new_query, "")), ext

    # Generic fallback for non-twimg image URLs
    suffix = Path(parsed.path).suffix.lstrip(".").lower()
    if suffix in {"png", "jpg", "jpeg", "webp", "avif", "heic"}:
        ext = "jpg" if suffix == "jpeg" else suffix
    return url, ext


def compute_syndication_token(tweet_id: str) -> str:
    """Compute the deterministic token expected by cdn.syndication.twimg.com/tweet-result.

    Mirrors Twitter's embed JS:
      ((Number(id) / 1e15) * Math.PI).toString(36).replace(/(0+|\\.)/g, '')
    """
    value = (int(tweet_id) / 1e15) * math.pi
    base36 = _float_to_base36(value)
    return re.sub(r"(0+|\.)", "", base36)


def _float_to_base36(value: float, precision: int = 12) -> str:
    digits = "0123456789abcdefghijklmnopqrstuvwxyz"
    integer_part = int(value)
    frac_part = value - integer_part

    if integer_part == 0:
        int_str = "0"
    else:
        chars: list[str] = []
        n = integer_part
        while n > 0:
            n, rem = divmod(n, 36)
            chars.append(digits[rem])
        int_str = "".join(reversed(chars))

    frac_chars: list[str] = []
    for _ in range(precision):
        frac_part *= 36
        d = int(frac_part)
        frac_chars.append(digits[d])
        frac_part -= d
        if frac_part == 0:
            break

    return f"{int_str}.{''.join(frac_chars)}"


def _http_get_json(url: str) -> tuple[int, dict[str, Any] | None, str | None]:
    req = urllib.request.Request(
        url,
        headers={
            "User-Agent": USER_AGENT,
            "Accept": "application/json",
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=REQUEST_TIMEOUT_SECS) as resp:
            status = resp.status
            content_type = resp.headers.get("Content-Type", "")
            raw = resp.read().decode("utf-8", errors="replace")
            if not raw.strip():
                return status, None, f"Empty response body (Content-Type: {content_type})"
            try:
                return status, json.loads(raw), None
            except json.JSONDecodeError as e:
                snippet = re.sub(r"\s+", " ", raw[:200]).strip()
                return status, None, f"Non-JSON response (Content-Type: {content_type}): {snippet} ({e})"
    except urllib.error.HTTPError as e:
        body = e.read().decode("utf-8", errors="replace") if e.fp else ""
        try:
            parsed = json.loads(body) if body.strip() else None
        except json.JSONDecodeError:
            parsed = None
        snippet = re.sub(r"\s+", " ", body[:200]).strip()
        return e.code, parsed, f"HTTP {e.code}: {snippet or e.reason}"
    except (urllib.error.URLError, TimeoutError) as e:
        return 0, None, str(e)


def _clean_tweet_note(text: str | None) -> str | None:
    if not text:
        return None
    # vxtwitter keeps Twitter's trailing t.co media shortlink at the end of tweet text.
    cleaned = re.sub(r"(?:\s+https?://t\.co/[A-Za-z0-9]+)+\s*$", "", text).strip()
    return cleaned or None


def _suggest_tags(handle: str | None) -> list[str]:
    if not handle:
        return []
    clean = re.sub(r"[^a-z0-9_]", "", handle.strip().lstrip("@").lower())
    return [f"artist:{clean}"] if clean else []


def _classify_error_message(message: str | None, http_status: int | None) -> str:
    msg = (message or "").lower()
    if http_status == 429 or "rate limit" in msg:
        return "rate_limited"
    if any(k in msg for k in ("nsfw", "sensitive", "age", "protected", "private", "login", "unauthorized", "suspended")):
        return "needs_auth"
    if http_status == 404 or "not found" in msg or "deleted" in msg:
        return "not_found"
    if http_status in (401, 403):
        return "needs_auth"
    return "error"


def parse_fxtwitter_payload(ref: TweetRef, http_status: int, data: dict[str, Any] | None, err: str | None) -> ProviderResult:
    if not data:
        return ProviderResult(
            provider="fxtwitter",
            status=_classify_error_message(err, http_status),
            http_status=http_status,
            error=err or "No JSON payload",
            tweet_id=ref.tweet_id,
        )

    code = data.get("code", http_status)
    message = data.get("message")
    tweet = data.get("tweet")
    if not isinstance(tweet, dict):
        return ProviderResult(
            provider="fxtwitter",
            status=_classify_error_message(message or err, code),
            http_status=http_status,
            error=message or err or f"fxtwitter code={code}",
            tweet_id=ref.tweet_id,
        )

    author = tweet.get("author") or {}
    handle = author.get("screen_name") or ref.username
    author_name = author.get("name")
    canonical = f"https://x.com/{handle or 'i'}/status/{tweet.get('id') or ref.tweet_id}"
    text = (tweet.get("text") or "").strip() or None
    possibly_sensitive = tweet.get("possibly_sensitive")

    media = tweet.get("media") or {}
    photos = media.get("photos") or []
    videos = media.get("videos") or []

    images: list[ExtractedImage] = []
    for idx, photo in enumerate(photos):
        raw_url = photo.get("url")
        if not raw_url:
            continue
        orig_url, ext = to_orig_twimg_url(raw_url)
        images.append(
            ExtractedImage(
                index=idx,
                url=raw_url,
                orig_url=orig_url,
                ext=ext,
                width=photo.get("width"),
                height=photo.get("height"),
                alt_text=photo.get("altText") or None,
            )
        )

    status = "ok" if images else "no_images"
    return ProviderResult(
        provider="fxtwitter",
        status=status,
        http_status=http_status,
        tweet_id=str(tweet.get("id") or ref.tweet_id),
        author_handle=handle,
        author_name=author_name,
        canonical_source_url=canonical,
        note=text,
        possibly_sensitive=possibly_sensitive,
        has_video_or_gif=bool(videos),
        suggested_tags=_suggest_tags(handle),
        images=images,
    )


def parse_vxtwitter_payload(ref: TweetRef, http_status: int, data: dict[str, Any] | None, err: str | None) -> ProviderResult:
    if not data or "tweetID" not in data:
        msg = (data or {}).get("error") if isinstance(data, dict) else err
        return ProviderResult(
            provider="vxtwitter",
            status=_classify_error_message(msg or err, http_status),
            http_status=http_status,
            error=msg or err or "Missing tweet data",
            tweet_id=ref.tweet_id,
        )

    handle = data.get("user_screen_name") or ref.username
    author_name = data.get("user_name")
    tweet_id = str(data.get("tweetID") or ref.tweet_id)
    canonical = f"https://x.com/{handle or 'i'}/status/{tweet_id}"
    text = _clean_tweet_note(data.get("text"))
    possibly_sensitive = data.get("possibly_sensitive")

    media_ext = data.get("media_extended") or []
    images: list[ExtractedImage] = []
    has_video = False

    for item in media_ext:
        mtype = (item.get("type") or "").lower()
        if mtype in ("video", "gif"):
            has_video = True
            continue
        if mtype != "image":
            continue
        raw_url = item.get("url")
        if not raw_url:
            continue
        orig_url, ext = to_orig_twimg_url(raw_url)
        size = item.get("size") or {}
        images.append(
            ExtractedImage(
                index=len(images),
                url=raw_url,
                orig_url=orig_url,
                ext=ext,
                width=size.get("width"),
                height=size.get("height"),
                alt_text=item.get("altText") or None,
            )
        )

    return ProviderResult(
        provider="vxtwitter",
        status="ok" if images else "no_images",
        http_status=http_status,
        tweet_id=tweet_id,
        author_handle=handle,
        author_name=author_name,
        canonical_source_url=canonical,
        note=text,
        possibly_sensitive=possibly_sensitive,
        has_video_or_gif=has_video,
        suggested_tags=_suggest_tags(handle),
        images=images,
    )


def parse_syndication_payload(ref: TweetRef, http_status: int, data: dict[str, Any] | None, err: str | None) -> ProviderResult:
    if data is None:
        return ProviderResult(
            provider="syndication",
            status=_classify_error_message(err, http_status),
            http_status=http_status,
            error=err or "Empty syndication payload",
            tweet_id=ref.tweet_id,
        )

    typename = data.get("__typename", "")
    if typename == "TweetTombstone" or "tombstone" in data:
        tomb_text = ((data.get("tombstone") or {}).get("text") or {}).get("text") or "Tweet tombstone"
        return ProviderResult(
            provider="syndication",
            status=_classify_error_message(tomb_text, http_status),
            http_status=http_status,
            error=tomb_text,
            tweet_id=ref.tweet_id,
        )

    if not data.get("id_str") and not data.get("user"):
        return ProviderResult(
            provider="syndication",
            status="not_found",
            http_status=http_status,
            error="Empty tweet object returned by syndication (deleted, protected, age-restricted, or unavailable)",
            tweet_id=ref.tweet_id,
        )

    user = data.get("user") or {}
    handle = user.get("screen_name") or ref.username
    author_name = user.get("name")
    tweet_id = str(data.get("id_str") or ref.tweet_id)
    canonical = f"https://x.com/{handle or 'i'}/status/{tweet_id}"
    text = _clean_tweet_note(data.get("text"))
    possibly_sensitive = data.get("possibly_sensitive")

    images: list[ExtractedImage] = []
    has_video = False

    media_details = data.get("mediaDetails") or []
    if media_details:
        for item in media_details:
            mtype = (item.get("type") or "").lower()
            if mtype in ("video", "animated_gif"):
                has_video = True
                continue
            if mtype != "photo":
                continue
            raw_url = item.get("media_url_https") or item.get("media_url")
            if not raw_url:
                continue
            orig_url, ext = to_orig_twimg_url(raw_url)
            orig_info = item.get("original_info") or {}
            images.append(
                ExtractedImage(
                    index=len(images),
                    url=raw_url,
                    orig_url=orig_url,
                    ext=ext,
                    width=orig_info.get("width"),
                    height=orig_info.get("height"),
                    alt_text=item.get("ext_alt_text") or None,
                )
            )
    else:
        for photo in data.get("photos") or []:
            raw_url = photo.get("url")
            if not raw_url:
                continue
            orig_url, ext = to_orig_twimg_url(raw_url)
            images.append(
                ExtractedImage(
                    index=len(images),
                    url=raw_url,
                    orig_url=orig_url,
                    ext=ext,
                    width=photo.get("width"),
                    height=photo.get("height"),
                )
            )

    return ProviderResult(
        provider="syndication",
        status="ok" if images else "no_images",
        http_status=http_status,
        tweet_id=tweet_id,
        author_handle=handle,
        author_name=author_name,
        canonical_source_url=canonical,
        note=text,
        possibly_sensitive=possibly_sensitive,
        has_video_or_gif=has_video,
        suggested_tags=_suggest_tags(handle),
        images=images,
    )


def fetch_from_fxtwitter(ref: TweetRef) -> ProviderResult:
    user = ref.username or "i"
    url = f"https://api.fxtwitter.com/{user}/status/{ref.tweet_id}"
    status, data, err = _http_get_json(url)
    return parse_fxtwitter_payload(ref, status, data, err)


def fetch_from_vxtwitter(ref: TweetRef) -> ProviderResult:
    user = ref.username or "i"
    url = f"https://api.vxtwitter.com/{user}/status/{ref.tweet_id}"
    status, data, err = _http_get_json(url)
    return parse_vxtwitter_payload(ref, status, data, err)


def fetch_from_syndication(ref: TweetRef) -> ProviderResult:
    token = compute_syndication_token(ref.tweet_id)
    url = f"https://cdn.syndication.twimg.com/tweet-result?id={ref.tweet_id}&lang=en&token={token}"
    status, data, err = _http_get_json(url)
    return parse_syndication_payload(ref, status, data, err)


PROVIDERS = {
    "fxtwitter": fetch_from_fxtwitter,
    "vxtwitter": fetch_from_vxtwitter,
    "syndication": fetch_from_syndication,
}


def fetch_tweet(ref: TweetRef, provider: str = "auto") -> list[ProviderResult]:
    """Run one provider, all providers, or an auto fallback chain."""
    if provider == "all":
        return [fn(ref) for fn in PROVIDERS.values()]
    if provider in PROVIDERS:
        return [PROVIDERS[provider](ref)]

    # Auto fallback order: vxtwitter (most reliable) -> fxtwitter.
    # Twitter's syndication endpoint is omitted from auto because it is unreliable unauthenticated.
    attempts: list[ProviderResult] = []
    for name in ("vxtwitter", "fxtwitter"):
        res = PROVIDERS[name](ref)
        attempts.append(res)
        if res.status == "ok":
            return attempts
    return attempts


def probe_image_dimensions(data: bytes) -> tuple[int | None, int | None]:
    """Pure-Python header parser for PNG, JPEG, and WebP dimensions."""
    # PNG
    if len(data) >= 24 and data[:8] == b"\x89PNG\r\n\x1a\n" and data[12:16] == b"IHDR":
        w, h = struct.unpack(">II", data[16:24])
        return w, h

    # WebP (RIFF....WEBP)
    if len(data) >= 30 and data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        chunk = data[12:16]
        if chunk == b"VP8X" and len(data) >= 30:
            w = 1 + int.from_bytes(data[24:27], "little")
            h = 1 + int.from_bytes(data[27:30], "little")
            return w, h
        if chunk == b"VP8 " and len(data) >= 30:
            w, h = struct.unpack("<HH", data[26:30])
            return w & 0x3FFF, h & 0x3FFF
        if chunk == b"VP8L" and len(data) >= 25:
            bits = struct.unpack("<I", data[21:25])[0]
            return (bits & 0x3FFF) + 1, ((bits >> 14) & 0x3FFF) + 1

    # JPEG (SOF0..SOF3, SOF5..SOF7, SOF9..SOF11, SOF13..SOF15)
    if len(data) >= 4 and data[:2] == b"\xff\xd8":
        i = 2
        n = len(data)
        while i < n:
            while i < n and data[i] != 0xFF:
                i += 1
            while i < n and data[i] == 0xFF:
                i += 1
            if i >= n:
                break
            marker = data[i]
            i += 1
            if marker in (0xD8, 0xD9, 0x01) or (0xD0 <= marker <= 0xD7):
                continue
            if i + 2 > n:
                break
            seg_len = struct.unpack(">H", data[i : i + 2])[0]
            if seg_len < 2 or i + seg_len > n:
                break
            if marker in (0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF):
                if i + 7 <= n:
                    h, w = struct.unpack(">HH", data[i + 3 : i + 7])
                    return w, h
                break
            i += seg_len

    return None, None


def download_images(result: ProviderResult, out_dir: Path, keep_names: bool = False) -> None:
    out_dir.mkdir(parents=True, exist_ok=True)
    for img in result.images:
        req = urllib.request.Request(img.orig_url, headers={"User-Agent": USER_AGENT})
        with urllib.request.urlopen(req, timeout=REQUEST_TIMEOUT_SECS) as resp:
            blob = resp.read()
        sha = hashlib.sha256(blob).hexdigest()
        w, h = probe_image_dimensions(blob)
        img.sha256 = sha
        img.file_size = len(blob)
        if w and h:
            img.width = w
            img.height = h

        if keep_names:
            filename = f"{result.tweet_id}_{img.index}.{img.ext}"
            target = out_dir / filename
        else:
            subdir = out_dir / "media" / sha[:2]
            subdir.mkdir(parents=True, exist_ok=True)
            target = subdir / f"{sha}.{img.ext}"

        target.write_bytes(blob)
        img.saved_path = str(target)


def build_heliotrope_preview(result: ProviderResult) -> dict[str, Any]:
    """Render the extracted result in Heliotrope's portable booru post format."""
    return {
        "provider": result.provider,
        "status": result.status,
        "sources": [result.canonical_source_url] if result.canonical_source_url else [],
        "suggested_tags": result.suggested_tags,
        "note": result.note,
        "possibly_sensitive": result.possibly_sensitive,
        "has_video_or_gif": result.has_video_or_gif,
        "needs_webview_fallback": result.status == "needs_auth",
        "images": [asdict(img) for img in result.images],
        "error": result.error,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="PoC extractor for Twitter/X share links -> Heliotrope booru metadata & full-res images."
    )
    parser.add_argument(
        "input",
        help="Tweet URL or raw Android Share Sheet text containing a Twitter/X link",
    )
    parser.add_argument(
        "--provider",
        choices=["auto", "all", "fxtwitter", "vxtwitter", "syndication"],
        default="auto",
        help="Extraction backend strategy (default: auto fallback chain; 'all' compares all 3)",
    )
    parser.add_argument(
        "--download",
        type=Path,
        default=None,
        help="Optional output directory to download full-res images (uses Heliotrope media/<aa>/<sha256>.<ext> layout)",
    )
    parser.add_argument(
        "--keep-names",
        action="store_true",
        help="Save downloaded files as <tweet_id>_<idx>.<ext> instead of content-addressed media/<aa>/<sha256>.<ext>",
    )
    parser.add_argument(
        "--no-resolve-tco",
        action="store_true",
        help="Do not follow t.co short links",
    )
    args = parser.parse_args(argv)

    ref = extract_tweet_ref(args.input, resolve_tco=not args.no_resolve_tco)
    if not ref:
        print(json.dumps({"status": "invalid_url", "error": "No Twitter/X status URL found in input"}, indent=2))
        return 2

    attempts = fetch_tweet(ref, provider=args.provider)
    best = next((a for a in attempts if a.status == "ok"), attempts[-1])

    if args.download and best.status == "ok":
        download_images(best, args.download, keep_names=args.keep_names)

    if args.provider == "all":
        output = {
            "parsed_ref": asdict(ref),
            "canonical_url": ref.canonical_url,
            "providers": [build_heliotrope_preview(a) for a in attempts],
        }
    else:
        output = build_heliotrope_preview(best)
        if len(attempts) > 1:
            output["fallback_trace"] = [
                {"provider": a.provider, "status": a.status, "http_status": a.http_status, "error": a.error}
                for a in attempts
            ]

    print(json.dumps(output, indent=2, ensure_ascii=False))
    return 0 if best.status == "ok" else 1


if __name__ == "__main__":
    raise SystemExit(main())
