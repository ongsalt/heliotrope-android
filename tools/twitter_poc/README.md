# Twitter/X Image Extractor PoC

Zero-dependency Python 3 script to test extracting canonical source URLs, suggested `artist:` tags, captions, and full-resolution (`name=orig`) images from Twitter/X share links before wiring the hybrid extractor into the Android app.

## Usage

### 1. Default auto-fallback (`vxtwitter` -> `fxtwitter`)
```bash
python3 tools/twitter_poc/fetch_tweet.py "https://x.com/<user>/status/<id>?s=20&t=..."
```

### 2. Compare all 3 backends side-by-side (great for testing NSFW/age-gated vs normal tweets)
```bash
python3 tools/twitter_poc/fetch_tweet.py --provider all "https://x.com/<user>/status/<id>"
```

### 3. Download full-res images in Heliotrope content-addressed layout (`media/<aa>/<sha256>.<ext>`)
```bash
python3 tools/twitter_poc/fetch_tweet.py --download /tmp/heliotrope_poc "https://x.com/<user>/status/<id>"
```

### 4. Run unit tests
```bash
python3 -m unittest discover -s tools/twitter_poc -p 'test_*.py' -v
```

## Status Codes Returned
- `ok`: Full-res image URLs extracted cleanly without login.
- `no_images`: Tweet fetched, but contains no static images (text-only or video/GIF-only).
- `needs_auth`: Tweet is age-restricted/NSFW or protected — in Android, this triggers the authenticated WebView / local file fallback.
- `not_found`: Deleted or nonexistent tweet.
- `rate_limited` / `error`: Transient network or upstream error.
