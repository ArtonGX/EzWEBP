"""Filesystem-backed folder Library for organizing and managing saved WebP files."""

from __future__ import annotations

import io
import json
import os
import shutil
import struct
import threading
import uuid
from pathlib import Path
from typing import Callable, Optional

from PIL import Image

from app.media_info import probe_media, read_webp_frame_durations
from app.paths import make_unique_save_path

_RESERVED_WIN_NAMES = {
    "CON", "PRN", "AUX", "NUL",
    *(f"COM{i}" for i in range(1, 10)),
    *(f"LPT{i}" for i in range(1, 10)),
}

LIBRARY_EXTENSIONS = {".webp", ".gif"}
EMOTES_FOLDER = "Emotes"
_MAX_THUMB_CACHE = 256


def _is_lib_file(path: Path) -> bool:
    return path.is_file() and path.suffix.lower() in LIBRARY_EXTENSIONS


def sanitize_folder_name(name: str) -> str:
    """Validate and return a safe single-level Windows folder name."""
    raw = (name or "").strip()
    if not raw or raw in (".", ".."):
        raise ValueError("Please enter a valid folder name.")
    if any(sep in raw for sep in ("/", "\\")):
        raise ValueError("Folder names cannot contain slashes.")
    if ".." in raw:
        raise ValueError("Invalid folder name.")
    cleaned = "".join(ch for ch in raw if ord(ch) >= 32 and ch not in '<>:"|?*').strip(" .")
    if not cleaned:
        raise ValueError("Folder name contains only invalid characters.")
    if cleaned.upper() in _RESERVED_WIN_NAMES:
        raise ValueError(f"'{cleaned}' is a reserved Windows name.")
    return cleaned[:64]


def sanitize_file_stem(name: str) -> str:
    """Validate and return a safe filename stem (without .webp/.gif extension)."""
    raw = (name or "").strip()
    if raw.lower().endswith(".webp"):
        raw = raw[:-5].strip()
    elif raw.lower().endswith(".gif"):
        raw = raw[:-4].strip()
    if not raw or any(sep in raw for sep in ("/", "\\")) or raw in (".", ".."):
        raise ValueError("Please enter a valid filename.")
    cleaned = "".join(ch if ch not in '<>:"/\\|?*' else "_" for ch in raw).strip(" .")
    if len(cleaned) > 80:
        cleaned = cleaned[:80].rstrip(" ._")
    if not cleaned:
        raise ValueError("Filename contains only invalid characters.")
    if cleaned.upper() in _RESERVED_WIN_NAMES:
        raise ValueError(f"'{cleaned}' is a reserved Windows name.")
    return cleaned


def _write_riff_chunk(fourcc: bytes, payload: bytes) -> bytes:
    pad = b"\x00" if (len(payload) & 1) else b""
    return fourcc + struct.pack("<I", len(payload)) + payload + pad


def _try_slice_webp_lossless(src_path: Path, start_frame: int, end_frame: int) -> Optional[bytes]:
    """Slice independent full-canvas WebP ANMF frames verbatim with zero decode/re-encode."""
    try:
        raw = src_path.read_bytes()
        n = len(raw)
        if n < 12 or raw[:4] != b"RIFF" or raw[8:12] != b"WEBP":
            return None
        vp8x_payload: Optional[bytes] = None
        anim_payload: Optional[bytes] = None
        canvas_w = 0
        canvas_h = 0
        anmf_slices: list[tuple[int, int]] = []  # (payload_start, payload_end)
        off = 12
        while off + 8 <= n:
            fourcc = raw[off:off + 4]
            sz = struct.unpack_from("<I", raw, off + 4)[0]
            start = off + 8
            end = start + sz
            if end > n:
                return None
            if fourcc == b"VP8X" and sz >= 10:
                vp8x_payload = raw[start:start + 10]
                canvas_w = int.from_bytes(vp8x_payload[4:7], "little") + 1
                canvas_h = int.from_bytes(vp8x_payload[7:10], "little") + 1
            elif fourcc == b"ANIM" and sz >= 6:
                anim_payload = raw[start:start + 6]
            elif fourcc == b"ANMF" and sz >= 16:
                anmf_slices.append((start, end))
            off = end + (sz & 1)

        if not anmf_slices or canvas_w <= 0 or canvas_h <= 0:
            return None
        s = int(start_frame)
        e = int(end_frame)
        if s < 0 or e >= len(anmf_slices) or s > e:
            return None

        kept = anmf_slices[s:e + 1]
        for p_start, p_end in kept:
            fx = int.from_bytes(raw[p_start:p_start + 3], "little") * 2
            fy = int.from_bytes(raw[p_start + 3:p_start + 6], "little") * 2
            fw = int.from_bytes(raw[p_start + 6:p_start + 9], "little") + 1
            fh = int.from_bytes(raw[p_start + 9:p_start + 12], "little") + 1
            flags = raw[p_start + 15]
            # Require full-canvas, non-blending frames so dropping prior frames never alters output pixels.
            if fx != 0 or fy != 0 or fw != canvas_w or fh != canvas_h or not (flags & 0x02):
                return None

        if len(kept) == 1:
            p_start, p_end = kept[0]
            sub_off = p_start + 16
            alph: Optional[bytes] = None
            bs_cc: Optional[bytes] = None
            bs_data: Optional[bytes] = None
            while sub_off + 8 <= p_end:
                sc = raw[sub_off:sub_off + 4]
                ss = struct.unpack_from("<I", raw, sub_off + 4)[0]
                ss_start = sub_off + 8
                ss_end = ss_start + ss
                if ss_end > p_end:
                    return None
                if sc == b"ALPH":
                    alph = raw[ss_start:ss_end]
                elif sc in (b"VP8 ", b"VP8L"):
                    bs_cc = sc
                    bs_data = raw[ss_start:ss_end]
                sub_off = ss_end + (ss & 1)
            if bs_cc is None or bs_data is None:
                return None
            body = bytearray()
            if alph is not None:
                vp8x_single = bytearray(10)
                vp8x_single[0] = 0x10
                vp8x_single[4:7] = (canvas_w - 1).to_bytes(3, "little")
                vp8x_single[7:10] = (canvas_h - 1).to_bytes(3, "little")
                body.extend(_write_riff_chunk(b"VP8X", bytes(vp8x_single)))
                body.extend(_write_riff_chunk(b"ALPH", alph))
            body.extend(_write_riff_chunk(bs_cc, bs_data))
            return b"RIFF" + struct.pack("<I", 4 + len(body)) + b"WEBP" + bytes(body)

        body = bytearray()
        if vp8x_payload is not None:
            body.extend(_write_riff_chunk(b"VP8X", vp8x_payload))
        else:
            vp8x_fb = bytearray(10)
            vp8x_fb[0] = 0x02
            vp8x_fb[4:7] = (canvas_w - 1).to_bytes(3, "little")
            vp8x_fb[7:10] = (canvas_h - 1).to_bytes(3, "little")
            body.extend(_write_riff_chunk(b"VP8X", bytes(vp8x_fb)))
        body.extend(_write_riff_chunk(b"ANIM", anim_payload if anim_payload is not None else b"\x00\x00\x00\x00\x00\x00"))
        for p_start, p_end in kept:
            payload = raw[p_start:p_end]
            body.extend(_write_riff_chunk(b"ANMF", payload))
        return b"RIFF" + struct.pack("<I", 4 + len(body)) + b"WEBP" + bytes(body)
    except Exception:
        return None


class LibraryManager:
    """Manages real OS folders and .webp files under the configured Library root."""

    def __init__(self, get_root_fn: Callable[[], Path]) -> None:
        self._get_root_fn = get_root_fn
        self._lock = threading.RLock()
        self._meta_cache: dict[tuple[str, int, int], dict] = {}
        self._thumb_cache: dict[tuple[str, int, int, int, int], bytes] = {}
        self._scrub_cache: dict[tuple[str, int, int], dict[int, bytes]] = {}
        self._prewarm_inflight: set[tuple[str, int, int]] = set()

    def ensure_root(self) -> Path:
        root = Path(self._get_root_fn()).resolve()
        root.mkdir(parents=True, exist_ok=True)
        return root

    def _safe_folder_path(self, folder: str, must_exist: bool = False) -> Path:
        root = self.ensure_root()
        clean = (folder or "").strip()
        if not clean:
            return root
        valid_name = sanitize_folder_name(clean)
        candidate = (root / valid_name).resolve()
        try:
            candidate.relative_to(root)
        except ValueError as exc:
            raise ValueError("Invalid folder path.") from exc
        if candidate == root:
            return root
        if must_exist and not candidate.is_dir():
            raise FileNotFoundError(f"Folder '{valid_name}' not found.")
        return candidate

    def resolve_item_path(self, rel_path: str) -> Path:
        """Resolve a library-relative POSIX path to an existing .webp file safely."""
        root = self.ensure_root()
        raw = (rel_path or "").strip().replace("\\", "/").lstrip("/")
        if not raw or ".." in raw.split("/"):
            raise ValueError("Invalid library item path.")
        candidate = (root / raw).resolve()
        try:
            candidate.relative_to(root)
        except ValueError as exc:
            raise ValueError("Access outside Library folder is not allowed.") from exc
        if not candidate.is_file() or candidate.suffix.lower() not in LIBRARY_EXTENSIONS:
            raise FileNotFoundError("Saved media not found in Library.")
        return candidate

    def _probe_cached(self, file_path: Path, folder_name: str) -> dict:
        stat = file_path.stat()
        key = (str(file_path), stat.st_mtime_ns, stat.st_size)
        with self._lock:
            cached = self._meta_cache.get(key)
        if cached is not None:
            out = dict(cached)
            out["folder"] = folder_name
            out["rel_path"] = f"{folder_name}/{file_path.name}" if folder_name else file_path.name
            return out

        width, height, frame_count, duration, fps, is_animated = 0, 0, 1, None, None, False
        try:
            info = probe_media(str(file_path))
            width = info.width
            height = info.height
            frame_count = info.frame_count
            duration = info.duration
            fps = info.fps
            is_animated = info.is_animated
        except Exception:
            pass

        meta = {
            "name": file_path.name,
            "stem": file_path.stem,
            "format": file_path.suffix.lower().lstrip("."),
            "file_size": stat.st_size,
            "modified_at": round(stat.st_mtime, 3),
            "width": width,
            "height": height,
            "frame_count": frame_count,
            "duration": duration,
            "fps": fps,
            "is_animated": is_animated,
        }
        with self._lock:
            self._meta_cache[key] = meta
        out = dict(meta)
        out["folder"] = folder_name
        out["rel_path"] = f"{folder_name}/{file_path.name}" if folder_name else file_path.name
        return out

    def _favorites_path(self) -> Path:
        return self.ensure_root() / ".favorites.json"

    def _norm_rel(self, rel_path: str) -> str:
        return (rel_path or "").strip().replace("\\", "/").lstrip("/")

    def _load_favorites(self) -> set[str]:
        path = self._favorites_path()
        if not path.is_file():
            return set()
        try:
            raw = json.loads(path.read_text(encoding="utf-8"))
            if isinstance(raw, list):
                return {self._norm_rel(str(p)) for p in raw if str(p).strip()}
        except Exception:
            pass
        return set()

    def _save_favorites(self, favs: set[str]) -> None:
        path = self._favorites_path()
        tmp = path.parent / f".favorites_{uuid.uuid4().hex[:8]}.tmp"
        try:
            tmp.write_text(json.dumps(sorted(favs), indent=2), encoding="utf-8")
            os.replace(str(tmp), str(path))
        except Exception:
            if tmp.exists():
                tmp.unlink(missing_ok=True)
            raise

    def _prune_favorites(self, favs: set[str]) -> set[str]:
        root = self.ensure_root()
        valid: set[str] = set()
        for rel in favs:
            candidate = (root / rel).resolve()
            try:
                candidate.relative_to(root)
            except ValueError:
                continue
            if _is_lib_file(candidate):
                valid.add(rel)
        if valid != favs:
            try:
                self._save_favorites(valid)
            except Exception:
                pass
        return valid

    def _update_favorite_path(self, old_rel: str, new_rel: Optional[str]) -> None:
        old_n = self._norm_rel(old_rel)
        with self._lock:
            favs = self._load_favorites()
            if old_n not in favs:
                return
            favs.discard(old_n)
            if new_rel:
                favs.add(self._norm_rel(new_rel))
            self._save_favorites(favs)

    def toggle_favorite(self, rel_path: str) -> dict:
        target = self.resolve_item_path(rel_path)
        root = self.ensure_root()
        folder_name = "" if target.parent == root else target.parent.name
        norm_rel = f"{folder_name}/{target.name}" if folder_name else target.name
        with self._lock:
            favs = self._prune_favorites(self._load_favorites())
            if norm_rel in favs:
                favs.discard(norm_rel)
                is_fav = False
            else:
                favs.add(norm_rel)
                is_fav = True
            self._save_favorites(favs)
            fav_count = len(favs)
        return {"rel_path": norm_rel, "favorite": is_fav, "favorites_count": fav_count}

    def list_folders(self) -> dict:
        root = self.ensure_root()
        root_count = sum(1 for p in root.iterdir() if _is_lib_file(p))
        folders: list[dict] = []
        emotes_count = 0
        total_count = root_count
        for entry in sorted(root.iterdir(), key=lambda p: p.name.lower()):
            if entry.is_dir() and not entry.name.startswith("."):
                count = sum(1 for p in entry.iterdir() if _is_lib_file(p))
                if entry.name.lower() == EMOTES_FOLDER.lower():
                    emotes_count += count
                else:
                    folders.append({"name": entry.name, "count": count})
                total_count += count
        with self._lock:
            favs = self._prune_favorites(self._load_favorites())
        return {
            "library_dir": str(root),
            "folders": folders,
            "root_count": root_count,
            "emotes_count": emotes_count,
            "all_items_count": total_count - emotes_count,
            "total_count": total_count,
            "favorites_count": len(favs),
        }

    def create_folder(self, name: str) -> dict:
        safe = sanitize_folder_name(name)
        target = self._safe_folder_path(safe)
        if target.exists():
            raise ValueError(f"Folder '{safe}' already exists.")
        target.mkdir(parents=True, exist_ok=False)
        return {"name": safe, "count": 0}

    def rename_folder(self, old_name: str, new_name: str) -> dict:
        old_dir = self._safe_folder_path(old_name, must_exist=True)
        root = self.ensure_root()
        if old_dir == root:
            raise ValueError("Cannot rename the root Library folder.")
        safe_new = sanitize_folder_name(new_name)
        new_dir = self._safe_folder_path(safe_new)
        if new_dir == old_dir:
            count = sum(1 for p in old_dir.iterdir() if _is_lib_file(p))
            return {"name": old_dir.name, "count": count}
        if new_dir.exists() and new_dir.name.lower() != old_dir.name.lower():
            raise ValueError(f"Folder '{safe_new}' already exists.")
        old_dir.rename(new_dir)
        old_prefix = f"{old_dir.name}/"
        with self._lock:
            favs = self._load_favorites()
            updated = {
                (f"{safe_new}/{r[len(old_prefix):]}" if r.startswith(old_prefix) else r)
                for r in favs
            }
            if updated != favs:
                self._save_favorites(updated)
        count = sum(1 for p in new_dir.iterdir() if _is_lib_file(p))
        return {"name": safe_new, "count": count}

    def delete_folder(self, name: str, keep_files: bool = True) -> dict:
        target = self._safe_folder_path(name, must_exist=True)
        root = self.ensure_root()
        if target == root:
            raise ValueError("Cannot delete the root Library folder.")
        moved = 0
        deleted = 0
        remapped: dict[str, str] = {}
        if keep_files:
            for entry in list(target.iterdir()):
                if _is_lib_file(entry):
                    dest = make_unique_save_path(str(root), entry.stem, entry.suffix.lower())
                    shutil.move(str(entry), dest)
                    remapped[f"{target.name}/{entry.name}"] = Path(dest).name
                    moved += 1
            shutil.rmtree(target, ignore_errors=False)
        else:
            deleted = sum(1 for p in target.iterdir() if _is_lib_file(p))
            shutil.rmtree(target, ignore_errors=False)
        old_prefix = f"{target.name}/"
        with self._lock:
            favs = self._load_favorites()
            next_favs: set[str] = set()
            for r in favs:
                if r.startswith(old_prefix):
                    if keep_files and r in remapped:
                        next_favs.add(remapped[r])
                else:
                    next_favs.add(r)
            if next_favs != favs:
                self._save_favorites(next_favs)
        return {"deleted_folder": target.name, "moved_files": moved, "deleted_files": deleted}

    def list_items(
        self,
        folder: Optional[str] = "__all__",
        query: str = "",
        sort: str = "newest",
        include_emotes: bool = False,
    ) -> list[dict]:
        root = self.ensure_root()
        items: list[dict] = []

        with self._lock:
            favs = self._prune_favorites(self._load_favorites())

        if folder == "__all__" or folder == "__favorites__" or folder is None:
            for p in root.iterdir():
                if _is_lib_file(p):
                    items.append(self._probe_cached(p, ""))
            for sub in sorted(root.iterdir(), key=lambda x: x.name.lower()):
                if sub.is_dir() and not sub.name.startswith("."):
                    if (
                        folder != "__favorites__"
                        and not include_emotes
                        and sub.name.lower() == EMOTES_FOLDER.lower()
                    ):
                        continue
                    for p in sub.iterdir():
                        if _is_lib_file(p):
                            items.append(self._probe_cached(p, sub.name))
            if folder == "__favorites__":
                items = [it for it in items if it["rel_path"] in favs]
        elif folder == "":
            for p in root.iterdir():
                if _is_lib_file(p):
                    items.append(self._probe_cached(p, ""))
        elif folder in (EMOTES_FOLDER, "__emotes__") or folder.lower() == EMOTES_FOLDER.lower():
            target = self._safe_folder_path(EMOTES_FOLDER, must_exist=False)
            if target.is_dir():
                for p in target.iterdir():
                    if _is_lib_file(p):
                        items.append(self._probe_cached(p, target.name))
        else:
            target = self._safe_folder_path(folder, must_exist=True)
            for p in target.iterdir():
                if _is_lib_file(p):
                    items.append(self._probe_cached(p, target.name))

        for it in items:
            it["favorite"] = it["rel_path"] in favs

        q = (query or "").strip().lower()
        if q:
            items = [
                it for it in items
                if q in it["name"].lower() or q in it["folder"].lower()
            ]

        sort_key = (sort or "newest").lower()
        if sort_key == "oldest":
            items.sort(key=lambda x: x["modified_at"])
        elif sort_key == "smallest":
            items.sort(key=lambda x: x["file_size"])
        elif sort_key == "largest":
            items.sort(key=lambda x: x["file_size"], reverse=True)
        elif sort_key == "name":
            items.sort(key=lambda x: x["name"].lower())
        else:
            items.sort(key=lambda x: x["modified_at"], reverse=True)
        return items

    def save_webp(self, src_path: str, filename: str, folder: str = "") -> dict:
        if not src_path or not os.path.isfile(src_path):
            raise FileNotFoundError("Source media file not found.")
        target_dir = self._safe_folder_path(folder, must_exist=False)
        target_dir.mkdir(parents=True, exist_ok=True)
        ext = ".gif" if src_path.lower().endswith(".gif") else ".webp"
        stem = sanitize_file_stem(filename)
        dest_str = make_unique_save_path(str(target_dir), stem, ext)
        shutil.copy2(src_path, dest_str)
        dest_path = Path(dest_str)
        root = self.ensure_root()
        folder_name = "" if target_dir == root else target_dir.name
        item = self._probe_cached(dest_path, folder_name)
        return {"saved_path": str(dest_path), "item": item}

    def replace_webp(self, rel_path: str, src_path: str) -> dict:
        """Atomically overwrite an existing Library item with `src_path` (supports .webp/.gif switch)."""
        if not src_path or not os.path.isfile(src_path):
            raise FileNotFoundError("Source media file not found.")
        target = self.resolve_item_path(rel_path)
        root = self.ensure_root()
        folder_name = "" if target.parent == root else target.parent.name
        src_ext = ".gif" if src_path.lower().endswith(".gif") else ".webp"
        tgt_ext = target.suffix.lower()
        dest = target
        changing_ext = src_ext != tgt_ext
        if changing_ext:
            candidate = target.with_suffix(src_ext)
            if candidate.exists():
                candidate = Path(make_unique_save_path(str(target.parent), target.stem, src_ext))
            dest = candidate
        tmp_dest = dest.parent / f".replace_{uuid.uuid4().hex[:8]}{src_ext}"
        try:
            shutil.copy2(src_path, tmp_dest)
            os.replace(str(tmp_dest), str(dest))
            if changing_ext and target.exists():
                target.unlink(missing_ok=True)
        except Exception:
            if tmp_dest.exists():
                tmp_dest.unlink(missing_ok=True)
            raise
        item = self._probe_cached(dest, folder_name)
        if changing_ext:
            old_rel = f"{folder_name}/{target.name}" if folder_name else target.name
            self._update_favorite_path(old_rel, item["rel_path"])
        return {"saved_path": str(dest), "item": item}

    def rename_item(self, rel_path: str, new_name: str) -> dict:
        src = self.resolve_item_path(rel_path)
        ext = src.suffix.lower()
        new_stem = sanitize_file_stem(new_name)
        dest = src.parent / f"{new_stem}{ext}"
        if dest == src:
            root = self.ensure_root()
            folder_name = "" if src.parent == root else src.parent.name
            return self._probe_cached(src, folder_name)
        if dest.exists() and dest.name.lower() != src.name.lower():
            raise ValueError(f"A file named '{new_stem}{ext}' already exists in this folder.")
        src.rename(dest)
        root = self.ensure_root()
        folder_name = "" if dest.parent == root else dest.parent.name
        old_rel = f"{folder_name}/{src.name}" if folder_name else src.name
        item = self._probe_cached(dest, folder_name)
        self._update_favorite_path(old_rel, item["rel_path"])
        return item

    def move_item(self, rel_path: str, target_folder: str) -> dict:
        src = self.resolve_item_path(rel_path)
        root = self.ensure_root()
        old_folder = "" if src.parent == root else src.parent.name
        old_rel = f"{old_folder}/{src.name}" if old_folder else src.name
        dest_dir = self._safe_folder_path(target_folder, must_exist=False)
        dest_dir.mkdir(parents=True, exist_ok=True)
        if dest_dir == src.parent:
            return self._probe_cached(src, old_folder)
        dest_str = make_unique_save_path(str(dest_dir), src.stem, src.suffix.lower())
        shutil.move(str(src), dest_str)
        dest = Path(dest_str)
        folder_name = "" if dest_dir == root else dest_dir.name
        item = self._probe_cached(dest, folder_name)
        self._update_favorite_path(old_rel, item["rel_path"])
        return item

    def delete_item(self, rel_path: str) -> bool:
        src = self.resolve_item_path(rel_path)
        root = self.ensure_root()
        folder_name = "" if src.parent == root else src.parent.name
        old_rel = f"{folder_name}/{src.name}" if folder_name else src.name
        src.unlink()
        self._update_favorite_path(old_rel, None)
        return True

    def move_items(
        self,
        rel_paths: list[str],
        target_folder: str,
        create_if_missing: bool = False,
    ) -> dict:
        """Move multiple saved WebPs into `target_folder`, optionally creating the folder first."""
        if not rel_paths:
            raise ValueError("No WebPs selected.")
        clean_folder = (target_folder or "").strip()
        if clean_folder:
            clean_folder = sanitize_folder_name(clean_folder)
            dest_dir = self._safe_folder_path(clean_folder, must_exist=not create_if_missing)
            if create_if_missing:
                dest_dir.mkdir(parents=True, exist_ok=True)
        moved: list[dict] = []
        for rp in rel_paths:
            try:
                moved.append(self.move_item(str(rp), clean_folder))
            except FileNotFoundError:
                continue
        return {"items": moved, "moved_count": len(moved), "target_folder": clean_folder}

    def delete_items(self, rel_paths: list[str]) -> dict:
        """Delete multiple saved WebPs from the Library."""
        if not rel_paths:
            raise ValueError("No WebPs selected.")
        deleted = 0
        for rp in rel_paths:
            try:
                self.delete_item(str(rp))
                deleted += 1
            except FileNotFoundError:
                continue
        return {"deleted_count": deleted}

    def inspect_item_frames(self, rel_path: str) -> dict:
        """Return frame metadata, exact per-frame durations, and sampled filmstrip indices."""
        src = self.resolve_item_path(rel_path)
        root = self.ensure_root()
        folder_name = "" if src.parent == root else src.parent.name
        is_gif = src.suffix.lower() == ".gif"
        durations_ms: list[int] = []
        webp_durs = [] if is_gif else read_webp_frame_durations(str(src))
        with Image.open(src) as im:
            width, height = im.size
            n_frames = int(getattr(im, "n_frames", 1) or 1)
            for idx in range(n_frames):
                if is_gif:
                    im.seek(idx)
                    raw_dur = im.info.get("duration", 100)
                    dur = raw_dur if isinstance(raw_dur, (int, float)) and raw_dur > 0 else 100
                else:
                    dur = webp_durs[idx] if idx < len(webp_durs) else 100
                durations_ms.append(max(10, int(dur)))
        total_ms = sum(durations_ms)
        max_thumbs = 16
        if n_frames <= max_thumbs:
            filmstrip_indices = list(range(n_frames))
        else:
            step = (n_frames - 1) / (max_thumbs - 1)
            filmstrip_indices = sorted({round(i * step) for i in range(max_thumbs)})
        result = {
            "rel_path": f"{folder_name}/{src.name}" if folder_name else src.name,
            "name": src.name,
            "stem": src.stem,
            "format": "gif" if is_gif else "webp",
            "folder": folder_name,
            "width": width,
            "height": height,
            "frame_count": n_frames,
            "durations_ms": durations_ms,
            "total_duration_ms": total_ms,
            "filmstrip_indices": filmstrip_indices,
        }
        if n_frames > 1:
            self.prewarm_item_frames(rel_path)
        return result

    def prewarm_item_frames(self, rel_path: str, max_dim: int = 720) -> None:
        """Decode and cache frames sequentially once in a background thread so scrubbing is O(1)."""
        try:
            src = self.resolve_item_path(rel_path)
            stat = src.stat()
        except Exception:
            return
        item_key = (str(src), stat.st_mtime_ns, stat.st_size)
        with self._lock:
            if item_key in self._scrub_cache or item_key in self._prewarm_inflight:
                return
            self._prewarm_inflight.add(item_key)

        def _worker() -> None:
            frames_map: dict[int, bytes] = {}
            try:
                with Image.open(src) as im:
                    n_frames = max(1, int(getattr(im, "n_frames", 1) or 1))
                    max_cached = 180
                    if n_frames <= max_cached:
                        target_indices = set(range(n_frames))
                    else:
                        step = (n_frames - 1) / (max_cached - 1)
                        target_indices = {round(i * step) for i in range(max_cached)}
                        target_indices.add(0)
                        target_indices.add(n_frames - 1)
                    for idx in range(n_frames):
                        im.seek(idx)
                        if idx not in target_indices:
                            continue
                        frame = im.convert("RGBA")
                        if max_dim > 0 and max(frame.size) > max_dim:
                            frame.thumbnail((max_dim, max_dim), Image.Resampling.BILINEAR)
                        buf = io.BytesIO()
                        frame.save(buf, format="WEBP", quality=72, method=0)
                        frame.close()
                        frames_map[idx] = buf.getvalue()
                if frames_map:
                    with self._lock:
                        if len(self._scrub_cache) >= 2:
                            self._scrub_cache.pop(next(iter(self._scrub_cache)), None)
                        self._scrub_cache[item_key] = frames_map
            except Exception:
                pass
            finally:
                with self._lock:
                    self._prewarm_inflight.discard(item_key)

        threading.Thread(target=_worker, daemon=True).start()

    def render_item_frame(
        self,
        rel_path: str,
        frame_index: int,
        max_dim: int = 720,
        fast: bool = False,
    ) -> bytes:
        """Render a single frame from a saved Library WebP/GIF as WebP bytes (cached)."""
        src = self.resolve_item_path(rel_path)
        stat = src.stat()
        safe_max = int(max_dim or 0)
        idx_req = int(frame_index)
        item_key = (str(src), stat.st_mtime_ns, stat.st_size)

        # Fast RAM lookup from sequential pre-warm cache
        if safe_max >= 480:
            with self._lock:
                scrub_map = self._scrub_cache.get(item_key)
                if scrub_map:
                    hit = scrub_map.get(idx_req)
                    if hit is not None:
                        return hit
                    if fast:
                        nearest_idx = min(scrub_map.keys(), key=lambda k: abs(k - idx_req))
                        if abs(nearest_idx - idx_req) <= 3:
                            return scrub_map[nearest_idx]

        cache_key = (str(src), stat.st_mtime_ns, stat.st_size, idx_req, safe_max)
        with self._lock:
            cached = self._thumb_cache.get(cache_key)
        if cached is not None:
            return cached

        with Image.open(src) as im:
            n_frames = int(getattr(im, "n_frames", 1) or 1)
            idx = max(0, min(idx_req, n_frames - 1))
            im.seek(idx)
            frame = im.copy().convert("RGBA")
        if safe_max > 0 and max(frame.size) > safe_max:
            resample = Image.Resampling.BILINEAR if fast else Image.Resampling.LANCZOS
            frame.thumbnail((safe_max, safe_max), resample)
        buf = io.BytesIO()
        frame.save(
            buf,
            format="WEBP",
            quality=72 if fast else 78,
            method=0 if fast else 2,
        )
        frame.close()
        data = buf.getvalue()
        if not fast:
            with self._lock:
                if len(self._thumb_cache) >= _MAX_THUMB_CACHE:
                    oldest_key = next(iter(self._thumb_cache))
                    self._thumb_cache.pop(oldest_key, None)
                self._thumb_cache[cache_key] = data
        return data

    def trim_item(
        self,
        rel_path: str,
        start_frame: int,
        end_frame: int,
        replace: bool = False,
        new_name: Optional[str] = None,
    ) -> dict:
        """Trim a saved Library WebP/GIF to `[start_frame, end_frame]` inclusive."""
        src = self.resolve_item_path(rel_path)
        root = self.ensure_root()
        folder_name = "" if src.parent == root else src.parent.name
        ext = src.suffix.lower()
        is_gif = ext == ".gif"

        # Fast path: lossless zero-decode RIFF WebP ANMF slicing for independent frames
        sliced_bytes = None if is_gif else _try_slice_webp_lossless(src, start_frame, end_frame)
        if sliced_bytes is not None:
            if replace:
                tmp_dest = src.parent / f".trim_{uuid.uuid4().hex[:8]}{ext}"
                try:
                    tmp_dest.write_bytes(sliced_bytes)
                    os.replace(str(tmp_dest), str(src))
                except Exception:
                    if tmp_dest.exists():
                        tmp_dest.unlink(missing_ok=True)
                    raise
                dest_path = src
            else:
                raw_name = (new_name or "").strip() or f"{src.stem}_trimmed"
                stem = sanitize_file_stem(raw_name)
                dest_str = make_unique_save_path(str(src.parent), stem, ext)
                dest_path = Path(dest_str)
                dest_path.write_bytes(sliced_bytes)
            item = self._probe_cached(dest_path, folder_name)
            return {"saved_path": str(dest_path), "item": item}

        webp_durs = [] if is_gif else read_webp_frame_durations(str(src))

        kept_frames: list[Image.Image] = []
        kept_durations: list[int] = []
        with Image.open(src) as im:
            n_frames = int(getattr(im, "n_frames", 1) or 1)
            s = int(start_frame)
            e = int(end_frame)
            if s < 0 or e >= n_frames or s > e:
                raise ValueError(f"Invalid trim range: {s}..{e} for {n_frames} frame(s).")
            for idx in range(s, e + 1):
                im.seek(idx)
                kept_frames.append(im.convert("RGBA"))
                if is_gif:
                    raw_dur = im.info.get("duration", 100)
                    dur = raw_dur if isinstance(raw_dur, (int, float)) and raw_dur > 0 else 100
                else:
                    dur = webp_durs[idx] if idx < len(webp_durs) else 100
                kept_durations.append(max(10, int(dur)))

        def _write_trimmed(dest: Path) -> None:
            if is_gif:
                from app.converter import _save_pillow_gif

                _save_pillow_gif(kept_frames, kept_durations, str(dest), quality=85, loop=0)
            else:
                from app.converter import _save_pillow_webp

                _save_pillow_webp(kept_frames, kept_durations, str(dest), quality=85, effort=4, lossless=False, loop=0)

        try:
            if replace:
                tmp_dest = src.parent / f".trim_{uuid.uuid4().hex[:8]}{ext}"
                try:
                    _write_trimmed(tmp_dest)
                    os.replace(str(tmp_dest), str(src))
                except Exception:
                    if tmp_dest.exists():
                        tmp_dest.unlink(missing_ok=True)
                    raise
                dest_path = src
            else:
                raw_name = (new_name or "").strip() or f"{src.stem}_trimmed"
                stem = sanitize_file_stem(raw_name)
                dest_str = make_unique_save_path(str(src.parent), stem, ext)
                dest_path = Path(dest_str)
                _write_trimmed(dest_path)
        finally:
            for f in kept_frames:
                f.close()

        item = self._probe_cached(dest_path, folder_name)
        return {"saved_path": str(dest_path), "item": item}
