"""Playback providers and recommendations shared by Amber Classic and Studio."""
import base64
import concurrent.futures as futures
import html
import os
import shutil
import subprocess
from pathlib import Path
import ipaddress
import json
import re
import secrets
import socket
import threading
import time
import unicodedata
from dataclasses import dataclass
from urllib.parse import quote, urlencode, urljoin, urlsplit, urlunsplit

import requests
import urllib3
from Crypto.Cipher import DES
from Crypto.Util.Padding import unpad
from flask import Response, jsonify, request

PROVIDERS = ("jiosaavn", "youtube")
YOUTUBE_ENGINES = ("innertubex", "classic", "yt-dlp")
ENGINE_NAMES = {"innertubex": "InnerTubeX", "classic": "Classic direct", "yt-dlp": "yt-dlp"}
ENGINE_TIMEOUTS = {"innertubex": 12, "classic": 7}
MODES = {"youtube", "jiosaavn", "both"}
QUALITIES = {"high", "medium", "low"}
VIDEO_ID = re.compile(r"[A-Za-z0-9_-]{11}\Z")
TRACK_ID = re.compile(r"[A-Za-z0-9_-]{1,128}\Z")
VIDEO_VERSIONS = re.compile(r"\b(remix|live|acoustic|unplugged|instrumental|karaoke|sped[ -]up|nightcore|slowed|demo|cover|extended edit|radio edit)\b", re.I)
DECORATION = re.compile(r"\s*[-–(\[]\s*(?:official|audio|video|lyrics|remaster|feat\.?|ft\.|with\b|from\b).*$", re.I)
RENDITION = re.compile(r"_(12|48|96|160|320)\.(mp4|m4a|aac|mp3)(?=[?#]|$)", re.I)
USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/134.0.0.0 Safari/537.36"
SAAVN_HEADERS = {"User-Agent": USER_AGENT}
SEARCH_HEADERS = {**SAAVN_HEADERS, "Accept": "application/json", "Cookie": "explicit_content=1"}
JSON_LIMIT = 1024 * 1024
POOL = futures.ThreadPoolExecutor(max_workers=12, thread_name_prefix="amber-music")
SLOTS = threading.BoundedSemaphore(24)


@dataclass(frozen=True)
class Stream:
    provider: str
    name: str
    url: str
    headers: dict
    quality: str
    lossless: bool = False
    bitrate: int = 0
    seconds: int = 0
    mime: str = ""
    trusted: bool = False
    artwork: str = ""
    engine: str = ""


def submit(fn, *args):
    if not SLOTS.acquire(blocking=False):
        return None
    try:
        task = POOL.submit(fn, *args)
    except BaseException:
        SLOTS.release()
        raise
    task.add_done_callback(lambda _: SLOTS.release())
    return task


def checked_url(url):
    parsed = urlsplit(str(url))
    if (parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.password
            or parsed.port not in (443, None) or len(url) > 8000 or any(c.isspace() for c in url)):
        raise ValueError("Use a public HTTPS URL")
    return parsed


class PinnedResponse:
    def __init__(self, response, pool):
        self.response, self.pool = response, pool
        self.headers, self.status = response.headers, response.status

    def close(self):
        self.response.close()
        self.pool.close()

    def read(self, count):
        return self.response.read(count, decode_content=True)

    def chunks(self):
        return self.response.stream(128 * 1024, decode_content=False)


def public_get(url, headers=None):
    """Resolve and pin each HTTPS hop, including redirects from upstream URLs."""
    headers = dict(headers or {})
    for _ in range(4):
        parsed = checked_url(url)
        host = parsed.hostname.encode("idna").decode()
        addresses = list(dict.fromkeys(
            item[4][0] for item in socket.getaddrinfo(host, 443, type=socket.SOCK_STREAM)
        ))
        if not addresses or any(not ipaddress.ip_address(ip).is_global or
                                ipaddress.ip_address(ip).is_multicast for ip in addresses):
            raise ValueError("Private or reserved addresses are unavailable")
        pool = urllib3.HTTPSConnectionPool(
            addresses[0], port=443, server_hostname=host, assert_hostname=host,
            cert_reqs="CERT_REQUIRED", ca_certs=requests.certs.where(),
        )
        try:
            target = urlunsplit(("", "", parsed.path or "/", parsed.query, ""))
            response = pool.urlopen("GET", target, headers={**headers, "Host": host, "Accept-Encoding": "identity"},
                                    preload_content=False, redirect=False, retries=False,
                                    timeout=urllib3.Timeout(connect=4, read=8))
        except BaseException:
            pool.close()
            raise
        out = PinnedResponse(response, pool)
        if out.status not in (301, 302, 303, 307, 308) or not out.headers.get("Location"):
            return out
        new_url = urljoin(url, out.headers["Location"])
        out.close()
        if checked_url(new_url).hostname != parsed.hostname:
            headers = {key: value for key, value in headers.items()
                       if key.lower() in ("range", "accept", "user-agent")}
        url = new_url
    raise ValueError("Too many redirects")


def get_json(url, headers=None, trusted=False):
    if trusted:
        with requests.get(url, headers=headers, stream=True, allow_redirects=False, timeout=(4, 7)) as response:
            response.raise_for_status()
            if response.status_code != 200:
                raise ValueError("Unexpected catalog redirect")
            data = response.raw.read(JSON_LIMIT + 1, decode_content=True)
    else:
        response = public_get(url, headers)
        try:
            if response.status != 200:
                raise ValueError("Catalog unavailable")
            data = response.read(JSON_LIMIT + 1)
        finally:
            response.close()
    if len(data) > JSON_LIMIT:
        raise ValueError("Catalog response is too large")
    value = json.loads(data)
    if not isinstance(value, dict):
        raise ValueError("Expected a catalog object")
    return value


def text(value, limit=300):
    return html.unescape(str(value or "")).strip()[:limit]


def seconds(value):
    try:
        parts = [float(chunk) for chunk in str(value).split(":")]
        total = 0
        for part in parts:
            total = total * 60 + part
        return max(0, min(86400, int(total)))
    except (ValueError, OverflowError, TypeError):
        return 0


def duration(value):
    try:
        n = float(value)
        return seconds(n / 1000 if n > 10000 else n)
    except (TypeError, ValueError):
        return seconds(value)


def clock(value):
    if not value:
        return ""
    hours, rem = divmod(value, 3600)
    mins, secs = divmod(rem, 60)
    return f"{hours}:{mins:02}:{secs:02}" if hours else f"{mins}:{secs:02}"


def words(value):
    return set(re.findall(r"[^\W_]+", unicodedata.normalize("NFC", value).casefold())) - {"the", "and"}


def core(value):
    return DECORATION.sub("", value).strip()


def score(track, candidate):
    wanted, actual = track["title"], candidate["title"]
    versions = lambda title: {m.group(0).casefold().replace("-", " ") for m in VIDEO_VERSIONS.finditer(title)}
    if versions(wanted) != versions(actual) or ("preview" in words(actual) and "preview" not in words(wanted)):
        return 0
    a, b = words(core(wanted)), words(core(actual))
    title_score = len(a & b) / max(1, len(a | b))
    wanted_artists = [words(x) for x in re.split(r"[,•&]", track["artist"]) if words(x)]
    credits = words(candidate["artist"])
    artist_score = max((len(x & credits) / len(x) for x in wanted_artists), default=.65)
    if title_score < .55 or artist_score < .5:
        return 0
    s1, s2 = track["seconds"], candidate["seconds"]
    duration_score = .25
    if s1 and s2:
        if abs(s1 - s2) > max(15, s1 * .08):
            return 0
        duration_score = min(1, max(0, (15 - abs(s1 - s2)) / 13))
    if not s1 or not s2:
        if title_score < .9 or artist_score < .9:
            return 0
    return title_score * .5 + artist_score * .3 + duration_score * .2


def track_data(raw):
    raw = raw if isinstance(raw, dict) else {}
    ident = text(raw.get("id"), 128)
    artist = text(raw.get("artist") or raw.get("channel") or raw.get("sub"))
    if artist.endswith(" - Topic"):
        artist = artist[:-8]
    artist = re.split(r"\s*•\s*", artist, maxsplit=1)[0]
    return {"id": ident if TRACK_ID.fullmatch(ident) else "",
            "title": text(raw.get("title"), 500), "artist": artist,
            "seconds": seconds(raw.get("seconds") or raw.get("duration") or raw.get("dur")),
            "album": text(raw.get("album")), "live": raw.get("live") is True}


def query_for(track):
    return " ".join(filter(None, (core(track["title"]), track["artist"]))).strip()


def saavn_rows(query, limit=12):
    if not query:
        return []
    params = {"__call": "search.getResults", "_format": "json", "_marker": 0, "api_version": 4,
              "ctx": "android", "p": 1, "n": limit, "q": query}
    data = get_json("https://www.jiosaavn.com/api.php?" + urlencode(params, quote_via=quote), SEARCH_HEADERS, trusted=True)
    output = []
    results = data.get("results")
    for raw in results[:limit] if isinstance(results, list) else []:
        if not isinstance(raw, dict) or not isinstance(raw.get("more_info"), dict):
            continue
        details = raw["more_info"]
        ident, title = text(raw.get("id"), 60), text(raw.get("title"), 500)
        encrypted = details.get("encrypted_media_url")
        if not ident or not title or not isinstance(encrypted, str):
            continue
        artist_map = details.get("artistMap")
        artists = artist_map.get("primary_artists", []) if isinstance(artist_map, dict) else []
        artists = artists if isinstance(artists, list) else []
        artist = ", ".join(text(entry.get("name")) for entry in artists if isinstance(entry, dict))
        image = artwork_url(raw.get("image")) or artwork_url(details.get("image"))
        key = "saavn-" + base64.urlsafe_b64encode(ident.encode()).decode().rstrip("=")
        output.append(dict(id=key, title=title, artist=artist, seconds=seconds(details.get("duration")),
                           album=text(details.get("album")), encrypted=encrypted,
                           high=str(details.get("320kbps")).lower() == "true", thumbnail=image))
    return output


def search_item(row):
    return {"id": row["id"], "title": row["title"], "channel": row["artist"], "album": row.get("album", ""),
            "duration": clock(row["seconds"]), "thumbnail": row.get("thumbnail", ""), "catalog": "jiosaavn"}


def saavn_stream(track, quality):
    rows = saavn_rows(query_for(track), 10)
    if track["id"].startswith("saavn-"):
        exact = [row for row in rows if row["id"] == track["id"]]
        rows = exact or rows
    ranked = sorted(((1 if row["id"] == track["id"] else score(track, row), row) for row in rows),
                    key=lambda entry: entry[0], reverse=True)
    for confidence, row in ranked[:4]:
        if confidence < .7:
            break
        try:
            encrypted = base64.b64decode(row["encrypted"].strip())
            link = unpad(DES.new(b"38346591", DES.MODE_ECB).decrypt(encrypted), 8).decode().strip()
            checked_url(link)
        except (ValueError, UnicodeError):
            continue
        rendition = RENDITION.search(link)
        actual = int(rendition.group(1)) if rendition else 0
        desired = {"medium": 160, "low": 96}.get(quality, 320 if row["high"] else 160)
        if rendition and actual != desired:
            alternative = link[:rendition.start()] + f"_{desired}.{rendition.group(2)}" + link[rendition.end():]
            try:
                test = public_get(alternative, {**SAAVN_HEADERS, "Range": "bytes=0-1"})
                try:
                    if test.status in (200, 206):
                        link, actual = alternative, desired
                finally:
                    test.close()
            except (OSError, ValueError, urllib3.exceptions.HTTPError):
                pass
        kind = "audio/aac" if link.split("?", 1)[0].lower().endswith(".aac") else "audio/mp4"
        return Stream("jiosaavn", "JioSaavn", link, SAAVN_HEADERS, f"AAC {actual} kbps" if actual else "AAC",
                      bitrate=actual, seconds=row["seconds"], mime=kind, artwork=row["thumbnail"])
    return None


def artwork_url(value):
    if isinstance(value, list):
        for item in reversed(value):
            url = artwork_url(item)
            if url:
                return url
        return ""
    if isinstance(value, dict):
        return artwork_url(value.get("url") or value.get("link"))
    if not isinstance(value, str):
        return ""
    value = html.unescape(value.strip())
    if value.startswith("//"):
        value = "https:" + value
    if value.startswith("http://"):
        value = "https://" + value[7:]
    try:
        host = checked_url(value).hostname or ""
    except (ValueError, TypeError):
        return ""
    domains = ("saavncdn.com", "ytimg.com", "ggpht.com", "googleusercontent.com")
    return value if any(host == d or host.endswith("." + d) for d in domains) else ""


def defaults():
    return {"schema": 3, "mode": "both", "quality": "high", "order": list(PROVIDERS),
            "policy": "priority", "preferred": "jiosaavn", "fallback": True, "local_first": False,
            "provider_quality": {}}


def normalize_config(raw):
    cfg = defaults()
    if not isinstance(raw, dict):
        return cfg
    for key, allowed in (("mode", MODES), ("quality", QUALITIES)):
        value = raw.get(key)
        if isinstance(value, str) and value in allowed:
            cfg[key] = value
    pq = raw.get("provider_quality")
    if isinstance(pq, dict):
        cfg["provider_quality"] = {k: v for k, v in pq.items() if k in PROVIDERS and isinstance(v, str) and v in QUALITIES}
    return cfg


def song_key(raw):
    t = track_data(raw)
    return (" ".join(sorted(words(core(t["title"])))), " ".join(sorted(words(t["artist"]))))


def mix_unique(lists, limit, exclude=()):
    if limit <= 0:
        return []
    used_ids = {track_data(item)["id"] for item in exclude}
    used_songs = {song_key(item) for item in exclude if track_data(item)["title"]}
    result = []
    for items in lists:
        if not isinstance(items, (list, tuple)):
            continue
        for item in items:
            t = track_data(item)
            key = song_key(item)
            if not t["id"] or not t["title"] or t["id"] in used_ids or key in used_songs:
                continue
            used_ids.add(t["id"])
            used_songs.add(key)
            result.append(item)
            if len(result) >= limit:
                return result
    return result


def desktop_bridge_location():
    """Optional local JVM bridge; never fetched or installed by a playback request."""
    java = shutil.which("java")
    if not java or not globals().get("__file__"):
        return None
    base = Path(__file__).resolve().parent
    for lib in (base / "engines" / "amber-resolver" / "lib",
                base / "engine_bridge" / "build" / "install" / "amber-resolver" / "lib"):
        if java and lib.is_dir() and any(lib.glob("amber-resolver*.jar")):
            return java, lib
    return None


def desktop_engine_info(engine, video_id, quality):
    if engine not in ENGINE_TIMEOUTS or not VIDEO_ID.fullmatch(video_id) or quality not in QUALITIES:
        return None
    location = desktop_bridge_location()
    if not location:
        return None
    java, lib = location
    args = [java, "-Xmx256m", "-cp", str(lib / "*"), "amber.bridge.MainKt", engine, video_id, quality]
    try:
        result = subprocess.run(args, capture_output=True, timeout=ENGINE_TIMEOUTS[engine],
                                creationflags=0x08000000 if os.name == "nt" else 0, check=False)
        if result.returncode or len(result.stdout) > 65536:
            return None
        info = json.loads(result.stdout)
        if not isinstance(info, dict) or info.get("video_id") != video_id or info.get("engine") != engine:
            return None
        # A separate host process may return only ordinary direct HTTPS audio.
        if info.get("ext") not in ("m4a", "webm") or not info.get("url"):
            return None
        headers = info.get("http_headers")
        if not isinstance(headers, dict):
            return None
        info["http_headers"] = {k: v for k, v in headers.items()
            if isinstance(k, str) and k.lower() in ("user-agent", "accept", "origin", "referer")
            and isinstance(v, str) and len(v) <= 2048 and "\r" not in v and "\n" not in v}
        return info
    except (OSError, ValueError, subprocess.SubprocessError):
        return None


class AmberMusic:
    def __init__(self, read_settings, write_settings, youtube_info, youtube_search, youtube_radio, library, local_stream):
        self.read_settings, self.write_settings = read_settings, write_settings
        self.youtube_info, self.youtube_search, self.youtube_radio = youtube_info, youtube_search, youtube_radio
        self.library, self.local_stream = library, local_stream
        self.lock = threading.RLock()
        self.tokens, self.cache, self.recs, self.video_matches = {}, {}, {}, {}

    def settings(self):
        raw = self.read_settings()
        return normalize_config(raw)

    def view_settings(self, config):
        view = dict(config)
        view["modules"] = [{"id": ident, "name": name, "enabled": True, "quality_options": ["high", "medium", "low"]}
                           for ident, name in (("jiosaavn", "JioSaavn"), ("youtube", "YouTube Music"))]
        ready = bool(desktop_bridge_location())
        view["youtube_engines"] = [{"id": e, "name": ENGINE_NAMES[e], "available": ready or e == "yt-dlp"} for e in YOUTUBE_ENGINES]
        return view

    def bounded_cache(self, cache, key, value, limit, ttl):
        now = time.monotonic()
        with self.lock:
            expired = [item for item, entry in cache.items() if entry[0] <= now]
            for item in expired:
                cache.pop(item, None)
            if key not in cache and len(cache) >= limit:
                cache.pop(next(iter(cache)))
            cache[key] = (now + ttl, value)

    def hit(self, cache, key):
        with self.lock:
            item = cache.get(key)
            return item[1] if item and item[0] > time.monotonic() else None

    def youtube(self, track, quality, allow_local=True, exclude=()):
        ident = track["id"]
        if not VIDEO_ID.fullmatch(ident):
            match_key = tuple(track.items())
            ident = self.hit(self.video_matches, match_key)
            if not ident:
                rows = self.youtube_search(query_for(track)) or []
                if not isinstance(rows, (list, tuple)):
                    return None
                best = max(((score(track, track_data(row)), row) for row in rows
                            if isinstance(row, dict) and VIDEO_ID.fullmatch(str(row.get("id", "")))),
                           default=(0, {}), key=lambda entry: entry[0])
                if best[0] < .7:
                    return None
                ident = best[1]["id"]
                self.bounded_cache(self.video_matches, match_key, ident, 128, 300)
        local_url = self.local_stream(ident) if allow_local and not exclude and quality in ("high", "lossless") else None
        if local_url:
            if local_url.startswith("/api/music/cached/"):
                return Stream("youtube", "YouTube Music", local_url, {}, "Cached audio", seconds=track["seconds"], trusted=True)
            return Stream("downloads", "Saved download", local_url, {}, "Local file", seconds=track["seconds"], trusted=True)
        for engine in YOUTUBE_ENGINES:
            if engine in exclude:
                continue
            # The old engine is always present; optional JVM engines fail closed.
            if engine != "yt-dlp" and (track["live"] or not desktop_bridge_location()):
                continue
            try:
                info = self.youtube_info(ident, quality) if engine == "yt-dlp" else desktop_engine_info(engine, ident, quality)
                if not isinstance(info, dict):
                    continue
                url = info.get("url", "")
                host = checked_url(url).hostname or ""
                if not (host == "googlevideo.com" or host.endswith(".googlevideo.com")):
                    continue
                codec = str(info.get("acodec") or "").lower()
                name = "Opus" if "opus" in codec else "AAC" if codec.startswith(("mp4a", "aac")) else "Audio"
                bitrate = seconds(info.get("abr"))
                label = f"{name} {bitrate} kbps" if bitrate else name
                mime = {"m4a": "audio/mp4", "webm": "audio/webm"}.get(info.get("ext"), "")
                headers = info.get("http_headers") or {}
                if not isinstance(headers, dict):
                    continue
                return Stream("youtube", "YouTube Music · " + ENGINE_NAMES[engine], url, headers, label,
                              bitrate=bitrate, seconds=seconds(info.get("duration")), mime=mime,
                              trusted=engine == "yt-dlp", engine=engine,
                              artwork=artwork_url(info.get("thumbnail")) or f"https://i.ytimg.com/vi/{ident}/hqdefault.jpg")
            except Exception:
                continue
        return None

    def select(self, track, config, exclude, refresh, requested=None):
        config = normalize_config(config)
        methods = {"youtube": self.youtube}
        if not track["live"]:
            methods["jiosaavn"] = saavn_stream
        ids = [ident for ident in PROVIDERS if ident in methods and ident not in exclude
               and (requested is None or requested == ident)]
        engine_excludes = set(exclude).intersection(YOUTUBE_ENGINES)
        if engine_excludes == set(YOUTUBE_ENGINES):
            ids = [ident for ident in ids if ident != "youtube"]
        bridge_ready = bool(desktop_bridge_location())
        key = (tuple(track.items()), tuple(ids), tuple(sorted(engine_excludes)), bridge_ready, config["quality"], tuple(sorted(config["provider_quality"].items())))
        hit = None if refresh else self.hit(self.cache, key)
        if hit:
            return hit
        # Sequential by design: never start YouTube until JioSaavn fails or times out.
        for ident in ids:
            quality = config["provider_quality"].get(ident, config["quality"])
            args = (track, quality, False) if ident == "youtube" else (track, quality)
            if ident == "youtube" and engine_excludes:
                args += (engine_excludes,)
            task = submit(methods[ident], *args)
            if task is None:
                continue
            try:
                result = task.result(timeout=12 if ident == "jiosaavn" else (44 if bridge_ready else 22))
            except Exception:
                task.cancel()
                continue
            if result and result.provider == ident:
                # Do not cache a fallback as the default: a later play should retry JioSaavn.
                if ident == ids[0] and (ident != "youtube" or not bridge_ready or result.engine in ("", "innertubex")):
                    self.bounded_cache(self.cache, key, result, 96, 95)
                return result
        return None

    def open_stream(self, value, byte_range):
        headers = dict(value.headers)
        if byte_range:
            headers["Range"] = byte_range
        if not value.trusted:
            response = public_get(value.url, headers)
            return response, response.status, response.chunks
        response = requests.get(value.url, headers={**headers, "Accept-Encoding": "identity"},
                                stream=True, allow_redirects=False, timeout=(8, 25))
        return response, response.status_code, lambda: response.iter_content(128 * 1024)

    def recommendation_rows(self, track, mode):
        query = track["artist"] or core(track["title"])
        key = ("related", track["id"], query, mode)
        hit = self.hit(self.recs, key)
        if hit is not None:
            return hit
        finders = []
        if mode != "jiosaavn":
            if VIDEO_ID.fullmatch(track["id"]):
                finders.append((self.youtube_radio, track["id"]))
            elif query:
                finders.append((self.youtube_search, query))
        if mode != "youtube" and query:
            finders.append((lambda q: [search_item(row) for row in saavn_rows(q, 15)], query))
        if not finders and mode != "jiosaavn" and query:
            finders.append((self.youtube_search, query))
        jobs = [task for method, seed in finders if (task := submit(method, seed))]
        rows = []
        if jobs:
            done, pending = futures.wait(jobs, timeout=8)
            for task in jobs:
                if task in pending:
                    task.cancel()
                if task in done:
                    try:
                        rows.append(task.result())
                    except Exception:
                        pass
        result = mix_unique(rows, 20, [track])
        if result:
            self.bounded_cache(self.recs, key, result, 72, 240)
        return result

    def home(self):
        mode = self.settings()["mode"]
        lib = self.library()
        lib = lib if isinstance(lib, dict) else {}
        recent = lib.get("recent", [])
        liked = lib.get("liked", [])
        recent = recent[:12] if isinstance(recent, list) else []
        liked = liked[:12] if isinstance(liked, list) else []
        seed_rows = mix_unique((recent, liked), 3)
        if not seed_rows:
            seed_rows = [{"id": "DuaLipaSeed", "title": "One Kiss", "channel": "Calvin Harris, Dua Lipa"}]
            if mode != "jiosaavn":
                seed_rows[0]["id"] = "DkeiKbqa02g"
        picks = self.recommendation_rows(track_data(seed_rows[0]), mode)
        second = seed_rows[1] if len(seed_rows) > 1 else None
        shelves = []
        def shelf(ident, title, sub, rows):
            if rows:
                shelves.append(dict(id=ident, title=title, subtitle=sub, items=rows[:12]))
        shelf("resume", "Jump back in", "Recently played", mix_unique((recent,), 8))
        shelf("quick", "Quick picks", "Inspired by your listening", picks)
        if second:
            artist = track_data(second)["artist"]
            more = mix_unique((self.recommendation_rows(track_data(second), mode),), 10, picks)
            shelf("related", f"More like {second.get('title') or artist}", "Based on another recent favorite", more)
        shelf("favorites", "Your favorites", "Songs you’ve liked", mix_unique((liked,), 8))
        return shelves


def install(app, *, read_settings, write_settings, youtube_info, youtube_search, youtube_radio, library, local_stream):
    music = AmberMusic(read_settings, write_settings, youtube_info, youtube_search, youtube_radio, library, local_stream)

    @app.route("/api/music/settings", methods=["GET", "POST"])
    def amber_music_settings():
        with music.lock:
            config = music.settings()
            if request.method == "POST":
                data = request.get_json(silent=True)
                if not isinstance(data, dict):
                    return jsonify(error="Expected a settings object"), 400
                mode, quality = data.get("mode", config["mode"]), data.get("quality", config["quality"])
                if not isinstance(mode, str) or mode not in MODES or not isinstance(quality, str) or quality not in QUALITIES:
                    return jsonify(error="Invalid playback setting"), 400
                config.update(mode=mode, quality=quality)
                unknown = set(data) - {"mode", "quality", "provider_quality"}
                if unknown:
                    return jsonify(error="Unsupported music setting"), 400
                if "provider_quality" in data:
                    pq = data["provider_quality"]
                    if not isinstance(pq, dict) or any(k not in PROVIDERS or not isinstance(v, str) or v not in QUALITIES | {"global"} for k, v in pq.items()):
                        return jsonify(error="Invalid provider quality"), 400
                    config["provider_quality"] = pq
                config = normalize_config(config)
                try:
                    music.write_settings(config)
                except (OSError, ValueError):
                    return jsonify(error="Could not save settings to disk. Try again."), 500
            return jsonify(music.view_settings(config))

    @app.post("/api/music/resolve")
    def amber_music_resolve():
        data = request.get_json(silent=True)
        if not isinstance(data, dict):
            return jsonify(error="Expected a track object"), 400
        track = track_data(data.get("track"))
        if not track["id"] or not track["title"]:
            return jsonify(error="Missing track details"), 400
        excludes = data.get("exclude")
        exclude = {x for x in excludes[:20] if isinstance(x, str)} if isinstance(excludes, list) else set()
        config = music.settings()
        requested = data.get("provider")
        if requested is not None and (not isinstance(requested, str) or requested not in config["order"]):
            return jsonify(error="Unknown playback provider"), 400
        stream = music.select(track, config, exclude, data.get("refresh") is True, requested)
        if stream is None:
            return jsonify(error="No playable stream from the enabled sources."), 404
        token = secrets.token_urlsafe(24)
        if stream.url.startswith("/api/"):
            url = stream.url
        else:
            # Touching a playing lease renews it. A quiet or paused track keeps
            # its cached URL for hours, independent of future provider changes.
            music.bounded_cache(music.tokens, token, stream, 128, 7200)
            url = "/api/music/stream/" + token
        return jsonify(src=url, provider=stream.provider, name=stream.name, quality=stream.quality, seconds=stream.seconds, mime=stream.mime, artwork=stream.artwork, engine=stream.engine)

    @app.get("/api/music/stream/<token>")
    def amber_music_stream(token):
        value = music.hit(music.tokens, token)
        if not value:
            return jsonify(error="Playback link expired"), 404
        byte_range = request.headers.get("Range", "")
        if byte_range and not re.fullmatch(r"bytes=(?:\d{1,15}-\d{0,15}|-\d{1,15})", byte_range):
            return Response(status=416)
        try:
            response, status, chunks = music.open_stream(value, byte_range)
        except Exception:
            return jsonify(error="Audio server unavailable"), 502
        if status not in (200, 206, 416):
            response.close()
            return jsonify(error="Audio server rejected the request"), 502
        music.bounded_cache(music.tokens, token, value, 128, 7200)
        headers = {key: item for key, item in response.headers.items()
                   if key.lower() in ("content-type", "content-length", "content-range", "accept-ranges", "content-encoding")}
        if value.mime and (not response.headers.get("Content-Type") or "octet-stream" in response.headers.get("Content-Type", "")):
            headers["Content-Type"] = value.mime
        def body():
            try:
                yield from chunks()
            finally:
                response.close()
        out = Response(body(), status=status, headers=headers, direct_passthrough=True)
        out.call_on_close(response.close)
        return out

    @app.get("/api/music/search")
    def amber_music_search():
        q = request.args.get("q", "").strip()[:400]
        if music.settings()["mode"] == "youtube" or not q:
            return jsonify(results=[])
        try:
            return jsonify(results=[search_item(row) for row in saavn_rows(q, 20)])
        except Exception:
            return jsonify(error="JioSaavn search is temporarily unavailable", results=[]), 502

    @app.post("/api/music/related")
    def amber_music_related():
        data = request.get_json(silent=True)
        track = track_data(data.get("track") if isinstance(data, dict) else None)
        return jsonify(results=music.recommendation_rows(track, music.settings()["mode"]) if track["id"] else [])

    @app.get("/api/music/home")
    def amber_music_home():
        return jsonify(shelves=music.home())
    return music

# Ordered audio export. Uses the existing playback resolver, never accepts a
# client-supplied media URL, and does not add any access-control bypass.
import os
import hashlib
import shutil
import subprocess
import tempfile
from pathlib import Path

DOWNLOAD_ID = re.compile(r"(?:[A-Za-z0-9_-]{11}|saavn-[A-Za-z0-9_-]{1,90})\Z")
EXPORT_FORMATS = ("m4a", "mp3", "opus")
_EXPORT_LOCKS = [threading.Lock() for _ in range(64)]
_MAX_EXPORT_BYTES = 512 * 1024 * 1024

class ExportInterrupted(Exception):
    pass


def export_info(path):
    try:
        obj = json.loads(Path(str(path) + ".amber.json").read_text(encoding="utf-8"))
        if not isinstance(obj, dict):
            return {}
        return {"provider": text(obj.get("provider"), 30), "source": text(obj.get("source"), 60),
                "title": text(obj.get("title"), 500), "artist": text(obj.get("artist")),
                "quality": text(obj.get("quality"), 60), "engine": text(obj.get("engine"), 30), "seconds": seconds(obj.get("seconds")),
                "artwork": artwork_url(obj.get("artwork"))}
    except (OSError, ValueError, UnicodeError):
        return {}


def _export_cover(path, artwork):
    """Best effort: attach a bounded JPEG/PNG to the selected audio format."""
    if not artwork_url(artwork):
        return
    response = public_get(artwork, {"User-Agent": USER_AGENT, "Accept": "image/*"})
    try:
        if response.status != 200:
            return
        blob = response.read(4 * 1024 * 1024 + 1)
    finally:
        response.close()
    if len(blob) > 4 * 1024 * 1024:
        return
    mime = "image/jpeg" if blob.startswith(b"\xff\xd8\xff") else "image/png" if blob.startswith(b"\x89PNG\r\n\x1a\n") else ""
    if not mime:
        return
    if path.suffix == ".m4a":
        from mutagen.mp4 import MP4, MP4Cover
        f = MP4(path)
        f["covr"] = [MP4Cover(blob, imageformat=MP4Cover.FORMAT_JPEG if mime == "image/jpeg" else MP4Cover.FORMAT_PNG)]
    elif path.suffix == ".mp3":
        from mutagen.id3 import ID3, APIC, ID3NoHeaderError
        try:
            f = ID3(path)
        except ID3NoHeaderError:
            f = ID3()
        f.delall("APIC")
        f.add(APIC(encoding=3, mime=mime, type=3, desc="Cover", data=blob))
        f.save(path)
        return
    else:
        from mutagen.oggopus import OggOpus
        from mutagen.flac import Picture
        f = OggOpus(path)
        picture = Picture()
        picture.type, picture.mime, picture.data = 3, mime, blob
        f["metadata_block_picture"] = [base64.b64encode(picture.write()).decode("ascii")]
    f.save()


def ordered_audio_export(music, raw, config, destination, fmt, ffmpeg, embed, update, interrupted=lambda: False, existing=lambda: None):
    """Export permitted audio using JioSaavn first, YouTube Music second.

    The caller must obtain explicit download authorization from the user. A
    failed transfer, invalid audio or incomplete response advances the provider
    order; disk/conversion configuration errors do not. Output becomes visible
    only after verification and an atomic move in the destination filesystem.
    """
    track = track_data(raw)
    if not DOWNLOAD_ID.fullmatch(track['id']) or not track['title'] or track['live']:
        raise ValueError("Choose a non-live music track.")
    if fmt not in EXPORT_FORMATS or not ffmpeg:
        raise ValueError("FFmpeg is required to save audio in the selected format.")
    destination = Path(destination)
    config = normalize_config(config)
    def check():
        if interrupted():
            raise ExportInterrupted()
    lock = _EXPORT_LOCKS[int(hashlib.sha256(track['id'].encode()).hexdigest(), 16) % len(_EXPORT_LOCKS)]
    while not lock.acquire(timeout=.2):
        check()
    try:
        check()
        found = existing()
        if found:
            return found, export_info(found)
        if shutil.disk_usage(destination.parent).free < 50 * 1024 * 1024:
            raise OSError("Not enough free space to save audio.")
        kw = {"creationflags": 0x08000000} if os.name == "nt" else {}
        def run_ffmpeg(args):
            # Poll for cancellation while encoding, even on a slow system.
            with tempfile.TemporaryFile() as err:
                p = subprocess.Popen([ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", *args], stdout=subprocess.DEVNULL, stderr=err, **kw)
                started = time.monotonic()
                try:
                    while p.poll() is None:
                        check()
                        if time.monotonic() - started > 240:
                            raise RuntimeError("Audio conversion timed out.")
                        time.sleep(.1)
                    return p.returncode == 0
                finally:
                    if p.poll() is None:
                        p.kill()
                        p.wait()
        def candidates():
            for provider in PROVIDERS:
                excluded = set()
                for _ in range(len(YOUTUBE_ENGINES) if provider == "youtube" else 1):
                    check()
                    name = "JioSaavn" if provider == "jiosaavn" else "YouTube Music"
                    update(provider=provider, source=name, engine="", stage="Resolving " + name, progress=0, got=0, total=0, speed=0, eta=None)
                    try:
                        stream = music.select(track, config, excluded, True, requested=provider)
                    except ExportInterrupted:
                        raise
                    except Exception:
                        check()
                        break
                    check()
                    if not stream or stream.provider != provider or not stream.url.startswith("https://"):
                        break
                    engine = getattr(stream, "engine", "")
                    if engine in excluded:
                        break
                    if engine:
                        name = stream.name
                    update(provider=provider, source=name, engine=engine, stage="Connecting " + name)
                    yield provider, name, stream
                    if provider != "youtube" or engine not in YOUTUBE_ENGINES or engine == "yt-dlp":
                        break
                    # Don't return to an earlier engine after a transfer failed.
                    excluded.update(YOUTUBE_ENGINES[:YOUTUBE_ENGINES.index(engine)+1])
        for provider, name, stream in candidates():
            try:
                with tempfile.TemporaryDirectory(prefix=".amber-audio-", dir=destination.parent) as temp:
                    temp = Path(temp)
                    incoming, output = temp / "source.media", temp / ("audio." + fmt)
                    response, status, chunks = music.open_stream(stream, "")
                    try:
                        content_type = str(response.headers.get("Content-Type", "")).lower()
                        if status != 200 or any(x in content_type for x in ("text/", "json", "mpegurl", "dash+xml")):
                            raise ValueError("Source did not return a complete audio file.")
                        length = int(response.headers.get("Content-Length") or 0)
                        if length < 0 or length > _MAX_EXPORT_BYTES:
                            raise ValueError("Audio exceeds the download size limit.")
                        got, start, last = 0, time.monotonic(), 0
                        with incoming.open("wb") as f:
                            for chunk in chunks():
                                check()
                                if not chunk:
                                    continue
                                got += len(chunk)
                                now = time.monotonic()
                                if got > _MAX_EXPORT_BYTES or now - start > 600:
                                    raise ValueError("Audio download exceeded its limit.")
                                f.write(chunk)
                                if now - last >= .2:
                                    speed = int(got / max(.1, now-start))
                                    update(stage="Downloading " + name, got=got, total=length, progress=min(95, 95*got/length) if length else 0, speed=speed, eta=int(max(0,length-got)/speed) if length and speed else None)
                                    last = now
                        if not got or (length and length != got):
                            raise ValueError("Incomplete audio transfer.")
                    finally:
                        response.close()
                    check()
                    update(stage="Converting", progress=96, speed=0, eta=None)
                    args = ["-y", "-xerror", "-protocol_whitelist", "file,pipe", "-i", str(incoming), "-map", "0:a:0", "-vn", "-map_metadata", "-1"]
                    if embed:
                        args += ["-metadata", "title=" + track['title'], "-metadata", "artist=" + track['artist'], "-metadata", "album=" + track['album']]
                    # Preserve AAC quality without transcoding when possible.
                    copied = fmt == "m4a" and stream.mime == "audio/mp4" and run_ffmpeg(args + ["-c:a", "copy", "-movflags", "+faststart", str(output)])
                    if not copied:
                        codec = {"m4a": ["-c:a", "aac", "-b:a", "256k", "-movflags", "+faststart"], "mp3": ["-c:a", "libmp3lame", "-b:a", "192k"], "opus": ["-c:a", "libopus", "-b:a", "128k"]}[fmt]
                        if not run_ffmpeg(args + codec + [str(output)]):
                            raise ValueError("Source audio could not be converted.")
                    check()
                    if not output.is_file() or not output.stat().st_size:
                        raise ValueError("No audio output was created.")
                    update(stage="Verifying audio", progress=98)
                    verify_log = temp / "verify.txt"
                    if not run_ffmpeg(["-xerror", "-protocol_whitelist", "file,pipe", "-i", str(output), "-map", "0:a:0", "-progress", str(verify_log), "-f", "null", "-"]):
                        raise ValueError("Audio verification failed.")
                    times = re.findall(r"(?m)^out_time_us=(\d+)$", verify_log.read_text(encoding="utf-8"))
                    measured = max((int(t) for t in times), default=0) / 1000000
                    expected = stream.seconds or track["seconds"]
                    if measured <= 0 or (expected > 15 and measured < expected - max(5, expected * .10)):
                        raise ValueError("The source audio ended early.")
                    artwork = artwork_url(stream.artwork) or artwork_url(raw.get("thumb") or raw.get("thumbnail"))
                    if embed and artwork:
                        # A failed tag operation must not damage a verified file.
                        tagged = temp / ("tagged." + fmt)
                        try:
                            shutil.copyfile(output, tagged)
                            _export_cover(tagged, artwork)
                            if tagged.stat().st_size and run_ffmpeg(["-xerror", "-protocol_whitelist", "file,pipe", "-i", str(tagged), "-map", "0:a:0", "-f", "null", "-"]):
                                tagged.replace(output)
                        except Exception:
                            pass
                    check()
                    meta = {"provider": provider, "source": name, "engine": getattr(stream, "engine", ""), "quality": stream.quality, "title": track['title'], "artist": track['artist'], "artwork": artwork, "seconds": round(measured)}
                    meta_tmp = temp / "meta.json"
                    meta_tmp.write_text(json.dumps(meta, ensure_ascii=False), encoding="utf-8")
                    # Publish metadata first; Library scans only completed media.
                    sidecar = Path(str(destination) + ".amber.json")
                    meta_tmp.replace(sidecar)
                    try:
                        output.replace(destination)
                    except OSError:
                        sidecar.unlink(missing_ok=True)
                        raise
                    return destination, meta
            except ExportInterrupted:
                raise
            except OSError as exc:
                # Disk failures are not a reason to retry another provider.
                if getattr(exc, 'errno', None) in (13, 28, 30):
                    raise
                check()
            except Exception:
                check()
        raise RuntimeError("Neither JioSaavn nor YouTube Music provided complete playable audio.")
    finally:
        lock.release()
