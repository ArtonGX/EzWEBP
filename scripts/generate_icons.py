"""Generate EzWEBP logo assets (icon.png, icon.ico, and logo.svg) in app/ui/."""

from __future__ import annotations

from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
UI_DIR = ROOT / "app" / "ui"


def _render_logo(size: int = 1024) -> Image.Image:
    """Render a minimal obsidian tile with a crisp layered-frame motion mark + emerald accent."""
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img, "RGBA")

    # Outer rounded-square obsidian tile
    pad = int(size * 0.04)
    radius = int(size * 0.23)
    draw.rounded_rectangle(
        (pad, pad, size - pad, size - pad),
        radius=radius,
        fill=(20, 20, 24, 255),
        outline=(52, 52, 62, 255),
        width=max(2, int(size * 0.018)),
    )

    # Subtle inner hairline rim (pre-blended over #141418 so it stays crisp and understated)
    in_pad = int(size * 0.075)
    draw.rounded_rectangle(
        (in_pad, in_pad, size - in_pad, size - in_pad),
        radius=int(size * 0.195),
        fill=None,
        outline=(38, 38, 46, 255),
        width=max(1, int(size * 0.008)),
    )

    # Back offset stacked frame (emerald motion layer)
    back_box = (int(size * 0.30), int(size * 0.21), int(size * 0.80), int(size * 0.70))
    draw.rounded_rectangle(
        back_box,
        radius=int(size * 0.105),
        fill=(21, 52, 34, 255),
        outline=(34, 197, 94, 255),
        width=max(2, int(size * 0.048)),
    )

    # Front main frame (crisp white rounded square with solid dark interior)
    front_box = (int(size * 0.20), int(size * 0.31), int(size * 0.71), int(size * 0.80))
    draw.rounded_rectangle(
        front_box,
        radius=int(size * 0.105),
        fill=(20, 20, 24, 255),
        outline=(244, 244, 246, 255),
        width=max(2, int(size * 0.052)),
    )

    # Stylized play/motion prism inside the front frame
    cx = (front_box[0] + front_box[2]) * 0.50
    cy = (front_box[1] + front_box[3]) * 0.50
    tri = [
        (cx - size * 0.068, cy - size * 0.095),
        (cx - size * 0.068, cy + size * 0.095),
        (cx + size * 0.105, cy),
    ]
    draw.polygon(tri, fill=(34, 197, 94, 255))

    # Crisp corner sparkle dot on the back emerald frame (gives instant recognition at 16px)
    dot_r = size * 0.042
    dx, dy = size * 0.79, size * 0.22
    draw.ellipse((dx - dot_r, dy - dot_r, dx + dot_r, dy + dot_r), fill=(74, 222, 128, 255))

    return img


def main() -> None:
    UI_DIR.mkdir(parents=True, exist_ok=True)
    master = _render_logo(1024)

    png_256 = master.resize((256, 256), Image.Resampling.LANCZOS)
    png_path = UI_DIR / "icon.png"
    png_256.save(png_path, format="PNG")

    ico_path = UI_DIR / "icon.ico"
    ico_sizes = [(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)]
    master.save(ico_path, format="ICO", sizes=ico_sizes)

    svg_content = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64" width="64" height="64" role="img" aria-label="EzWEBP">
  <rect x="2.5" y="2.5" width="59" height="59" rx="15" fill="#141418" stroke="#34343e" stroke-width="1.5"/>
  <rect x="19" y="13.5" width="32" height="31.5" rx="7" fill="rgba(34,197,94,0.18)" stroke="#22c55e" stroke-width="3.2"/>
  <rect x="12.5" y="19.5" width="32.5" height="31.5" rx="7" fill="#141418" stroke="#f4f4f6" stroke-width="3.4"/>
  <path d="M24.5 29.2v12.2l10.6-6.1z" fill="#22c55e"/>
  <circle cx="50.5" cy="14" r="2.8" fill="#4ade80"/>
</svg>
"""
    svg_path = UI_DIR / "logo.svg"
    svg_path.write_text(svg_content, encoding="utf-8")

    print(f"Generated: {png_path.name}, {ico_path.name}, {svg_path.name}")


if __name__ == "__main__":
    main()
