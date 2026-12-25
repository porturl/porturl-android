#!/usr/bin/env python3
"""Automated Demo Mode screenshot generator for porturl-android using aglose/apksim.

Drives the unmodified signed release APK inside headless apksim Docker containers
across all Google Play form factors (phone, 7-inch tablet, 10-inch tablet, foldable,
and desktop/ChromeOS) and supported locales (en-US, de-DE).

Outputs:
  - Play API-managed screenshot directories (uploaded via Gradle Play Publisher):
      app/src/main/play/listings/<locale>/graphics/phone-screenshots/
      app/src/main/play/listings/<locale>/graphics/tablet-screenshots/
      app/src/main/play/listings/<locale>/graphics/large-tablet-screenshots/
  - Play Console UI-only screenshot directories (archived on releases & usable in docs):
      docs/screenshots/<locale>/foldable/
      docs/screenshots/<locale>/desktop/
"""

from __future__ import annotations

import argparse
import concurrent.futures
import dataclasses
import json
import os
import pathlib
import re
import secrets
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET
from typing import Iterable

DEFAULT_APKSIM_IMAGE = "ghcr.io/aglose/apksim:0.106.0"
DEFAULT_CLOCK = "2026-06-15T10:00:00Z"
DEFAULT_TIMEZONE = "UTC"
CONTROL_PORT_INTERNAL = 7400
PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"

REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent

LOCALE_STRINGS_FILES = {
    "en-US": REPO_ROOT / "app/src/main/res/values/strings.xml",
    "de-DE": REPO_ROOT / "app/src/main/res/values-de/strings.xml",
}

REQUIRED_STRING_KEYS = (
    "login_try_demo_button",
    "demo_banner_label",
    "menu_description",
    "settings_description",
    "back_description",
    "toggle_layout_description",
    "add_application_description",
    "app_detail_add_title",
    "app_detail_name_label",
    "manage_users_title",
    "select_user_hint",
    "color_source_predefined",
    "app_list_title",
)

# Defensive permission dialog accept buttons across EN/DE
PERMISSION_ALLOW_TEXTS = (
    "Allow",
    "While using the app",
    "Zulassen",
    "Bei Nutzung der App",
)

DEMO_USERS = ("Alex Demo", "Alex", "demo-admin")


@dataclasses.dataclass(frozen=True)
class DeviceTarget:
    name: str
    device_spec: str
    width: int
    height: int
    dpi: int
    output_subdir: str
    is_play_listing: bool
    flow: str
    show_cellular: bool = False


DEVICE_TARGETS: dict[str, list[DeviceTarget]] = {
    "phone": [
        DeviceTarget(
            name="phone",
            device_spec="1080x1920px@400dpi",
            width=1080,
            height=1920,
            dpi=400,
            output_subdir="phone-screenshots",
            is_play_listing=True,
            flow="standard",
            show_cellular=True,
        )
    ],
    "tablet-7in": [
        DeviceTarget(
            name="tablet-7in",
            device_spec="1200x1920px@320dpi",
            width=1200,
            height=1920,
            dpi=320,
            output_subdir="tablet-screenshots",
            is_play_listing=True,
            flow="standard",
            show_cellular=False,
        )
    ],
    "tablet-10in": [
        DeviceTarget(
            name="tablet-10in",
            device_spec="2560x1600px@320dpi",
            width=2560,
            height=1600,
            dpi=320,
            output_subdir="large-tablet-screenshots",
            is_play_listing=True,
            flow="standard",
            show_cellular=False,
        )
    ],
    "desktop": [
        DeviceTarget(
            name="desktop",
            device_spec="1920x1080px@240dpi",
            width=1920,
            height=1080,
            dpi=240,
            output_subdir="desktop",
            is_play_listing=False,
            flow="standard",
            show_cellular=False,
        )
    ],
    "foldable": [
        DeviceTarget(
            name="foldable-1x1",
            device_spec="1840x1840px@400dpi",
            width=1840,
            height=1840,
            dpi=400,
            output_subdir="foldable",
            is_play_listing=False,
            flow="foldable_1x1",
            show_cellular=True,
        ),
        DeviceTarget(
            name="foldable-4x3",
            device_spec="2048x1536px@320dpi",
            width=2048,
            height=1536,
            dpi=320,
            output_subdir="foldable",
            is_play_listing=False,
            flow="foldable_4x3",
            show_cellular=True,
        ),
        DeviceTarget(
            name="foldable-10x16",
            device_spec="1080x1728px@480dpi",
            width=1080,
            height=1728,
            dpi=480,
            output_subdir="foldable",
            is_play_listing=False,
            flow="foldable_10x16",
            show_cellular=True,
        ),
    ],
}

ALL_PROFILES = tuple(DEVICE_TARGETS.keys())
ALL_LOCALES = tuple(LOCALE_STRINGS_FILES.keys())


def output_dir_for(repo_root: pathlib.Path, locale: str, target: DeviceTarget) -> pathlib.Path:
    if target.is_play_listing:
        return repo_root / "app/src/main/play/listings" / locale / "graphics" / target.output_subdir
    return repo_root / "docs/screenshots" / locale / target.output_subdir


def unescape_android_string(raw: str) -> str:
    """Unescape common Android XML string escapes."""
    text = raw.strip()
    if len(text) >= 2 and text[0] == '"' and text[-1] == '"':
        text = text[1:-1]
    text = text.replace("\\'", "'")
    text = text.replace('\\"', '"')
    text = text.replace("\\n", "\n")
    text = text.replace("\\t", "\t")
    text = text.replace("\\\\", "\\")
    return text


def load_locale_strings(locale: str, repo_root: pathlib.Path = REPO_ROOT) -> dict[str, str]:
    """Load localized strings from Android strings.xml for the given BCP-47 locale."""
    if locale == "en-US":
        xml_path = repo_root / "app/src/main/res/values/strings.xml"
    elif locale == "de-DE":
        xml_path = repo_root / "app/src/main/res/values-de/strings.xml"
    else:
        raise ValueError(f"Unsupported locale: {locale}")

    if not xml_path.is_file():
        raise FileNotFoundError(f"Strings file not found: {xml_path}")

    tree = ET.parse(xml_path)
    root = tree.getroot()
    strings: dict[str, str] = {}
    for elem in root.findall("string"):
        name = elem.attrib.get("name")
        if not name:
            continue
        raw = "".join(elem.itertext())
        strings[name] = unescape_android_string(raw)

    missing = [k for k in REQUIRED_STRING_KEYS if not strings.get(k)]
    if missing:
        raise ValueError(f"Missing required string keys in {xml_path}: {', '.join(missing)}")
    return strings


def read_png_dimensions(path: pathlib.Path) -> tuple[int, int]:
    """Parse PNG IHDR chunk and return (width, height)."""
    data = path.read_bytes()
    if len(data) < 24 or data[:8] != PNG_SIGNATURE:
        raise ValueError(f"Invalid PNG signature: {path}")
    length, chunk_type = struct.unpack(">I4s", data[8:16])
    if chunk_type != b"IHDR" or length < 8:
        raise ValueError(f"Missing PNG IHDR header: {path}")
    width, height = struct.unpack(">II", data[16:24])
    if width <= 0 or height <= 0:
        raise ValueError(f"Invalid PNG dimensions {width}x{height}: {path}")
    return width, height


def verify_png(path: pathlib.Path, expected_width: int, expected_height: int) -> None:
    if not path.is_file() or path.stat().st_size == 0:
        raise ValueError(f"Screenshot file missing or empty: {path}")
    actual_w, actual_h = read_png_dimensions(path)
    if (actual_w, actual_h) != (expected_width, expected_height):
        raise ValueError(
            f"Screenshot {path} has dimensions {actual_w}x{actual_h}, "
            f"expected {expected_width}x{expected_height}"
        )


def optimize_png(path: pathlib.Path) -> None:
    oxipng = shutil.which("oxipng")
    if not oxipng:
        return
    subprocess.run(
        [oxipng, "-o", "2", "--strip", "safe", "--quiet", str(path)],
        check=True,
    )


def _load_status_font(size_px: int):
    from PIL import ImageFont

    candidates = (
        "/usr/share/fonts/truetype/roboto/Roboto-Medium.ttf",
        "/usr/share/fonts/truetype/roboto/Roboto-Bold.ttf",
        "/usr/share/fonts/truetype/noto/NotoSans-Medium.ttf",
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
        "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    )
    for font_path in candidates:
        if pathlib.Path(font_path).is_file():
            return ImageFont.truetype(font_path, size_px)
    return ImageFont.load_default()


def composite_system_bars(
    path: pathlib.Path,
    dpi: int,
    is_dark: bool,
    show_cellular: bool = True,
    clock_text: str = "10:00",
) -> None:
    """Overlay crisp Android status bar (24 dp) and gesture pill (24 dp) onto a PNG screenshot."""
    try:
        from PIL import Image, ImageDraw
    except ImportError as exc:
        raise RuntimeError(
            "Pillow (python3-pil) is required to composite Android system bars; "
            "install it or pass --no-system-bars."
        ) from exc

    scale = dpi / 160.0
    ss = 2  # 2x supersampling for clean anti-aliased icons and arcs

    with Image.open(path) as src:
        base = src.convert("RGBA")

    w, h = base.size
    icon_color = (255, 255, 255, 240) if is_dark else (26, 26, 26, 235)
    pill_color = (255, 255, 255, 217) if is_dark else (0, 0, 0, 190)

    def dp(v: float) -> float:
        return v * scale * ss

    overlay = Image.new("RGBA", (w * ss, h * ss), (0, 0, 0, 0))
    draw = ImageDraw.Draw(overlay)

    # Top status bar (24 dp height)
    bar_h = dp(24.0)
    bar_cy = bar_h / 2.0

    # Clock at 16 dp from left edge
    font = _load_status_font(max(1, round(dp(12.5))))
    bbox = draw.textbbox((0, 0), clock_text, font=font)
    text_h = bbox[3] - bbox[1]
    draw.text(
        (dp(16.0), bar_cy - text_h / 2.0 - bbox[1]),
        clock_text,
        fill=icon_color,
        font=font,
    )

    # Right-aligned icons starting at w - 16 dp
    cursor_right = w * ss - dp(16.0)

    # Battery icon (vertical pill: 9x13 dp body + centered 4x1.5 dp nub -> clean horizontal 22x11 dp)
    batt_nub_w = dp(2.0)
    batt_nub_h = dp(4.5)
    batt_w = dp(20.0)
    batt_h = dp(10.5)
    batt_left = cursor_right - batt_nub_w - batt_w
    batt_top = bar_cy - batt_h / 2.0
    stroke = max(1, round(dp(1.1)))
    draw.rounded_rectangle(
        [batt_left, batt_top, batt_left + batt_w, batt_top + batt_h],
        radius=dp(2.3),
        outline=icon_color,
        width=stroke,
    )
    pad = dp(2.0)
    draw.rounded_rectangle(
        [batt_left + pad, batt_top + pad, batt_left + batt_w - pad, batt_top + batt_h - pad],
        radius=dp(1.0),
        fill=icon_color,
    )
    draw.rounded_rectangle(
        [
            batt_left + batt_w + dp(0.6),
            bar_cy - batt_nub_h / 2.0,
            batt_left + batt_w + batt_nub_w,
            bar_cy + batt_nub_h / 2.0,
        ],
        radius=dp(0.6),
        fill=icon_color,
    )
    cursor_right = batt_left - dp(7.0)

    # Cellular signal bars (optional, 4 ascending bars)
    if show_cellular:
        sig_w = dp(12.0)
        sig_h = dp(10.5)
        sig_left = cursor_right - sig_w
        sig_bottom = bar_cy + sig_h / 2.0
        bar_w = dp(2.2)
        gap = (sig_w - 4 * bar_w) / 3.0
        heights = (0.32, 0.54, 0.77, 1.0)
        for i, frac in enumerate(heights):
            x0 = sig_left + i * (bar_w + gap)
            y0 = sig_bottom - sig_h * frac
            draw.rounded_rectangle(
                [x0, y0, x0 + bar_w, sig_bottom],
                radius=dp(0.5),
                fill=icon_color,
            )
        cursor_right = sig_left - dp(7.0)

    # Wi-Fi fan (15 x 11 dp: two arcs + bottom dot)
    wifi_w = dp(15.0)
    wifi_cx = cursor_right - wifi_w / 2.0
    wifi_cy = bar_cy + dp(4.8)
    dot_r = dp(2.4)
    draw.pieslice(
        [wifi_cx - dot_r, wifi_cy - dot_r, wifi_cx + dot_r, wifi_cy + dot_r],
        start=225,
        end=315,
        fill=icon_color,
    )
    arc_stroke = max(1, round(dp(1.6)))
    for radius in (dp(5.4), dp(8.8)):
        draw.arc(
            [wifi_cx - radius, wifi_cy - radius, wifi_cx + radius, wifi_cy + radius],
            start=225,
            end=315,
            fill=icon_color,
            width=arc_stroke,
        )

    # Bottom gesture navigation bar pill (108 x 4 dp centered in bottom 24 dp)
    pill_w = dp(108.0)
    pill_h = dp(4.0)
    nav_cy = h * ss - dp(12.0)
    draw.rounded_rectangle(
        [
            (w * ss - pill_w) / 2.0,
            nav_cy - pill_h / 2.0,
            (w * ss + pill_w) / 2.0,
            nav_cy + pill_h / 2.0,
        ],
        radius=pill_h / 2.0,
        fill=pill_color,
    )

    # Downsample overlay and alpha-composite onto base screenshot
    overlay_small = overlay.resize((w, h), resample=Image.Resampling.LANCZOS)
    composited = Image.alpha_composite(base, overlay_small)
    composited.convert("RGB").save(path, format="PNG")


def find_free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


def node_center(node: dict) -> tuple[int, int] | None:
    bounds = node.get("bounds")
    if isinstance(bounds, (list, tuple)) and len(bounds) == 4:
        x1, y1, x2, y2 = (int(v) for v in bounds)
        return ((x1 + x2) // 2, (y1 + y2) // 2)
    if isinstance(bounds, dict):
        if {"left", "top", "right", "bottom"} <= bounds.keys():
            return (
                (int(bounds["left"]) + int(bounds["right"])) // 2,
                (int(bounds["top"]) + int(bounds["bottom"])) // 2,
            )
        if {"x", "y", "width", "height"} <= bounds.keys():
            return (
                int(bounds["x"]) + int(bounds["width"]) // 2,
                int(bounds["y"]) + int(bounds["height"]) // 2,
            )
    if isinstance(bounds, str):
        nums = [int(n) for n in re.findall(r"-?\d+", bounds)]
        if len(nums) == 4:
            return ((nums[0] + nums[2]) // 2, (nums[1] + nums[3]) // 2)
    return None


class ApksimClient:
    """Thin client for aglose/apksim's line-oriented TCP control protocol."""

    def __init__(self, port: int, token: str, timeout: float = 60.0):
        deadline = time.monotonic() + timeout
        last_err: Exception | None = None
        while time.monotonic() < deadline:
            sock: socket.socket | None = None
            try:
                sock = socket.create_connection(("127.0.0.1", port), timeout=5.0)
                sock.settimeout(30.0)
                reader = sock.makefile("r", encoding="utf-8", errors="replace", newline="\n")
                writer = sock.makefile("w", encoding="utf-8", newline="\n")
                writer.write(f"auth {token}\n")
                writer.flush()
                reply = reader.readline().strip()
                if reply == "ok":
                    self.sock = sock
                    self.reader = reader
                    self.writer = writer
                    return
                last_err = RuntimeError(f"auth refused: {reply!r}")
                sock.close()
            except OSError as exc:
                last_err = exc
                if sock is not None:
                    sock.close()
            time.sleep(0.25)
        raise RuntimeError(f"Timed out connecting to apksim control port {port}: {last_err}")

    def close(self) -> None:
        for obj in (getattr(self, "reader", None), getattr(self, "writer", None), getattr(self, "sock", None)):
            if obj is not None:
                try:
                    obj.close()
                except OSError:
                    pass

    def send(self, command: str, check: bool = True) -> str:
        self.writer.write(command + "\n")
        self.writer.flush()
        reply = self.reader.readline()
        if not reply:
            raise RuntimeError(f"apksim closed connection while executing: {command}")
        reply = reply.strip()
        if check and reply.startswith("error:"):
            raise RuntimeError(f"apksim command failed ({command}): {reply}")
        return reply

    def quit(self) -> None:
        """Send quit and ignore immediate EOF/disconnect as apksim exits."""
        try:
            self.writer.write("quit\n")
            self.writer.flush()
            self.reader.readline()
        except OSError:
            pass

    def settle(self, max_ms: int = 15000, quiet_ms: int = 800) -> str:
        reply = self.send(f"settle {max_ms} {quiet_ms}", check=False)
        if reply.startswith("error:"):
            print(f"    [warn] settle did not fully quiet: {reply}", file=sys.stderr)
        return reply

    def ui_find(self, key: str, value: str, visible: bool = True) -> list[dict]:
        selector = f"{key}={value}"
        if visible:
            selector += " visible=true"
        reply = self.send(f"ui find {selector}", check=False)
        if not reply.startswith("{"):
            return []
        try:
            payload = json.loads(reply)
        except json.JSONDecodeError:
            return []
        nodes = payload.get("nodes")
        return nodes if isinstance(nodes, list) else []

    def has_text(self, value: str, visible: bool = True) -> bool:
        return bool(self.ui_find("text", value, visible=visible) or self.ui_find("desc", value, visible=visible))

    def wait_text(self, value: str, timeout_ms: int = 20000, dismiss_permissions: bool = False) -> None:
        deadline = time.monotonic() + (timeout_ms / 1000.0)
        while time.monotonic() < deadline:
            if dismiss_permissions:
                for perm_label in PERMISSION_ALLOW_TEXTS:
                    if self.ui_find("text", perm_label, visible=True):
                        self.send(f"tap-text {perm_label}", check=False)
                        time.sleep(0.3)
                        break
            if self.has_text(value, visible=True):
                return
            time.sleep(0.35)
        raise RuntimeError(f"Timed out after {timeout_ms} ms waiting for text/desc: {value!r}")

    def tap_text(self, value: str, wait_ms: int = 10000) -> None:
        if wait_ms > 0:
            self.wait_text(value, timeout_ms=wait_ms)
        reply = self.send(f"tap-text {value}", check=False)
        if reply.startswith("tapped"):
            return
        nodes = self.ui_find("text", value, visible=True) or self.ui_find("desc", value, visible=True)
        for node in nodes:
            center = node_center(node)
            if center is not None:
                self.send(f"tap {center[0]} {center[1]}")
                return
        raise RuntimeError(f"Could not tap {value!r}: {reply}")

    def tap_contains(self, substring: str) -> bool:
        nodes = self.ui_find("textContains", substring, visible=True)
        for node in nodes:
            center = node_center(node)
            if center is not None:
                self.send(f"tap {center[0]} {center[1]}")
                return True
        return False

    def scroll_until_visible(self, value: str, width: int, height: int, max_swipes: int = 8) -> None:
        cx = width // 2
        y_start = int(height * 0.72)
        y_end = int(height * 0.28)
        for attempt in range(max_swipes + 1):
            if self.has_text(value, visible=True):
                return
            if attempt < max_swipes:
                self.send(f"drag {cx} {y_start} {cx} {y_end} 350")
                self.settle(max_ms=10000, quiet_ms=400)
        raise RuntimeError(f"Could not find {value!r} after {max_swipes} scrolls")

    def scroll_and_tap(self, value: str, width: int, height: int, max_swipes: int = 8) -> None:
        self.scroll_until_visible(value, width, height, max_swipes=max_swipes)
        self.tap_text(value, wait_ms=0)

    def capture(
        self,
        container_name: str,
        dest_path: pathlib.Path,
        workdir: pathlib.Path,
        target: DeviceTarget,
        optimize: bool,
        is_dark: bool,
        draw_bars: bool,
    ) -> None:
        out_dir = workdir / "out"
        out_dir.mkdir(parents=True, exist_ok=True)
        container_path = f"/work/out/{container_name}"
        host_src = out_dir / container_name
        self.send(f"shot {container_path}")
        if not host_src.is_file():
            raise RuntimeError(f"apksim did not write screenshot to {host_src}")
        dest_path.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(host_src, dest_path)
        verify_png(dest_path, target.width, target.height)
        if draw_bars:
            composite_system_bars(
                dest_path,
                dpi=target.dpi,
                is_dark=is_dark,
                show_cellular=target.show_cellular,
            )
            verify_png(dest_path, target.width, target.height)
        if optimize:
            optimize_png(dest_path)
            verify_png(dest_path, target.width, target.height)
        size_kb = dest_path.stat().st_size / 1024.0
        print(f"    saved {dest_path.relative_to(REPO_ROOT)} ({target.width}x{target.height}, {size_kb:.1f} KiB)")


def wait_for_login(client: ApksimClient, strings: dict[str, str]) -> None:
    client.wait_text(strings["login_try_demo_button"], timeout_ms=30000, dismiss_permissions=True)
    client.settle(max_ms=10000, quiet_ms=600)


def enter_demo_mode(client: ApksimClient, strings: dict[str, str]) -> None:
    client.tap_text(strings["login_try_demo_button"], wait_ms=5000)
    client.wait_text(strings["demo_banner_label"], timeout_ms=20000, dismiss_permissions=False)
    # Give Coil SVG icons time to decode in Demo Mode.
    client.settle(max_ms=15000, quiet_ms=1000)


def open_add_application(client: ApksimClient, strings: dict[str, str]) -> None:
    client.tap_text(strings["add_application_description"], wait_ms=10000)
    client.wait_text(strings["app_detail_add_title"], timeout_ms=10000)
    client.settle(max_ms=12000, quiet_ms=700)
    client.tap_text(strings["app_detail_name_label"], wait_ms=10000)
    client.send("type Portainer")
    client.settle(max_ms=12000, quiet_ms=900)


def close_modal(client: ApksimClient, strings: dict[str, str]) -> None:
    client.tap_text("Close", wait_ms=10000)
    client.wait_text(strings["demo_banner_label"], timeout_ms=10000)
    client.settle(max_ms=10000, quiet_ms=600)


def open_drawer_item(client: ApksimClient, strings: dict[str, str], item_label: str) -> None:
    client.tap_text(strings["menu_description"], wait_ms=10000)
    client.settle(max_ms=10000, quiet_ms=500)
    client.tap_text(item_label, wait_ms=10000)
    client.settle(max_ms=12000, quiet_ms=700)


def select_first_demo_user_if_needed(client: ApksimClient, strings: dict[str, str]) -> None:
    if not client.has_text(strings["select_user_hint"], visible=True):
        return
    for candidate in DEMO_USERS:
        if client.tap_contains(candidate):
            client.settle(max_ms=10000, quiet_ms=600)
            return


def run_flow(
    client: ApksimClient,
    strings: dict[str, str],
    target: DeviceTarget,
    out_dir: pathlib.Path,
    workdir: pathlib.Path,
    optimize: bool,
    draw_bars: bool,
) -> None:
    def snap(filename: str, *, is_dark: bool) -> None:
        client.capture(
            f"{target.name}-{filename}",
            out_dir / filename,
            workdir,
            target,
            optimize,
            is_dark=is_dark,
            draw_bars=draw_bars,
        )

    wait_for_login(client, strings)

    if target.flow == "standard":
        # 7. Login screen (Light)
        snap("07-login.png", is_dark=False)

        # 1. Dashboard Grid (Light)
        enter_demo_mode(client, strings)
        snap("01-dashboard-light.png", is_dark=False)

        # 4. Add Application modal/screen (Light, with icon suggestions for "Portainer")
        open_add_application(client, strings)
        snap("04-add-application.png", is_dark=False)
        close_modal(client, strings)

        # 2. Dashboard Grid (Dark)
        client.send("appearance dark")
        client.settle(max_ms=12000, quiet_ms=700)
        snap("02-dashboard-dark.png", is_dark=True)

        # 3. Dashboard List view (Dark)
        client.tap_text(strings["toggle_layout_description"], wait_ms=10000)
        client.settle(max_ms=12000, quiet_ms=700)
        snap("03-dashboard-list.png", is_dark=True)

        # 6. Settings (Dark) — scroll to show Appearance & Color section cleanly
        open_drawer_item(client, strings, strings["settings_description"])
        client.scroll_until_visible(strings["color_source_predefined"], target.width, target.height, max_swipes=8)
        if target.name == "phone":
            cx = target.width // 2
            client.send(f"drag {cx} {int(target.height * 0.62)} {cx} {int(target.height * 0.44)} 300")
            client.settle(max_ms=10000, quiet_ms=500)
        snap("06-settings.png", is_dark=True)

        # 5. Manage Users (Light, Admin persona)
        client.tap_text(strings["back_description"], wait_ms=10000)
        client.wait_text(strings["demo_banner_label"], timeout_ms=10000)
        client.settle(max_ms=10000, quiet_ms=600)
        client.send("appearance light")
        client.settle(max_ms=12000, quiet_ms=700)
        open_drawer_item(client, strings, strings["manage_users_title"])
        select_first_demo_user_if_needed(client, strings)
        snap("05-users-admin.png", is_dark=False)
        return

    if target.flow == "foldable_1x1":
        enter_demo_mode(client, strings)
        snap("01-unfolded-1x1-dashboard-light.png", is_dark=False)
        open_add_application(client, strings)
        snap("02-unfolded-1x1-add-application.png", is_dark=False)
        return

    if target.flow == "foldable_4x3":
        enter_demo_mode(client, strings)
        client.send("appearance dark")
        client.settle(max_ms=12000, quiet_ms=700)
        snap("03-unfolded-4x3-dashboard-dark.png", is_dark=True)

        client.send("appearance light")
        client.settle(max_ms=12000, quiet_ms=700)
        open_drawer_item(client, strings, strings["manage_users_title"])
        select_first_demo_user_if_needed(client, strings)
        snap("04-unfolded-4x3-users-light.png", is_dark=False)
        return

    if target.flow == "foldable_10x16":
        snap("06-folded-10x16-login.png", is_dark=False)
        enter_demo_mode(client, strings)
        client.send("appearance dark")
        client.settle(max_ms=12000, quiet_ms=700)
        client.tap_text(strings["toggle_layout_description"], wait_ms=10000)
        client.settle(max_ms=12000, quiet_ms=700)
        snap("05-folded-10x16-dashboard-list.png", is_dark=True)
        return

    raise ValueError(f"Unknown flow: {target.flow}")


def run_target(
    apk_path: pathlib.Path,
    image: str,
    locale: str,
    target: DeviceTarget,
    optimize: bool,
    draw_bars: bool,
    repo_root: pathlib.Path = REPO_ROOT,
) -> None:
    print(f"==> [{locale}] {target.name} ({target.device_spec})")
    strings = load_locale_strings(locale, repo_root=repo_root)
    out_dir = output_dir_for(repo_root, locale, target)
    port = find_free_port()
    token = secrets.token_hex(24)

    with tempfile.TemporaryDirectory(prefix=f"apksim-{locale}-{target.name}-") as tmp:
        workdir = pathlib.Path(tmp)
        shutil.copy2(apk_path, workdir / "app.apk")
        (workdir / "control-token").write_text(token, encoding="utf-8")
        (workdir / "out").mkdir(exist_ok=True)
        # Ensure container user can write /work/out.
        os.chmod(workdir, 0o755)
        os.chmod(workdir / "out", 0o777)

        cmd = [
            "docker",
            "run",
            "-d",
            "--rm",
            "-p",
            f"127.0.0.1:{port}:{CONTROL_PORT_INTERNAL}",
            "-v",
            f"{workdir}:/work",
            image,
            "--headless",
            "--snapshot",
            "--fresh",
            "--no-network",
            "--device",
            target.device_spec,
            "--locale",
            locale,
            "--clock",
            DEFAULT_CLOCK,
            "--timezone",
            DEFAULT_TIMEZONE,
            "--control",
            str(CONTROL_PORT_INTERNAL),
            "--control-bind",
            "0.0.0.0",
            "--control-token-file",
            "/work/control-token",
            "/work/app.apk",
        ]
        started = subprocess.run(cmd, check=True, capture_output=True, text=True)
        container_id = started.stdout.strip()
        client: ApksimClient | None = None
        try:
            client = ApksimClient(port, token, timeout=60.0)
            client.send("animscale 0")
            run_flow(client, strings, target, out_dir, workdir, optimize, draw_bars)
            client.quit()
        except Exception:
            logs = subprocess.run(
                ["docker", "logs", container_id],
                capture_output=True,
                text=True,
                check=False,
            )
            sys.stderr.write(f"\n--- apksim logs [{locale}/{target.name}] ---\n")
            if logs.stdout:
                sys.stderr.write(logs.stdout)
            if logs.stderr:
                sys.stderr.write(logs.stderr)
            sys.stderr.write("--- end logs ---\n")
            raise
        finally:
            if client is not None:
                client.close()
            subprocess.run(
                ["docker", "stop", "-t", "3", container_id],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                check=False,
            )


def validate_existing(locales: Iterable[str], profiles: Iterable[str], repo_root: pathlib.Path = REPO_ROOT) -> None:
    errors: list[str] = []
    for locale in locales:
        try:
            load_locale_strings(locale, repo_root=repo_root)
        except Exception as exc:
            errors.append(f"Strings validation failed for {locale}: {exc}")

        for profile in profiles:
            for target in DEVICE_TARGETS[profile]:
                out_dir = output_dir_for(repo_root, locale, target)
                if not out_dir.is_dir():
                    errors.append(f"Missing screenshot directory: {out_dir}")
                    continue
                pngs = sorted(out_dir.glob("*.png"))
                if not pngs:
                    errors.append(f"No PNG screenshots found in: {out_dir}")
                    continue
                if target.is_play_listing and len(pngs) > 8:
                    errors.append(f"Too many Play Store screenshots ({len(pngs)} > 8) in: {out_dir}")

    if errors:
        for err in errors:
            print(f"ERROR: {err}", file=sys.stderr)
        sys.exit(1)
    print("Validation passed.")


def parse_csv(value: str, allowed: tuple[str, ...], flag: str) -> list[str]:
    items = [part.strip() for part in value.split(",") if part.strip()]
    if not items:
        raise argparse.ArgumentTypeError(f"{flag} must not be empty")
    invalid = [item for item in items if item not in allowed]
    if invalid:
        raise argparse.ArgumentTypeError(
            f"Invalid value(s) for {flag}: {', '.join(invalid)} (allowed: {', '.join(allowed)})"
        )
    return items


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=pathlib.Path, help="Path to the unmodified release APK")
    parser.add_argument(
        "--locales",
        default=",".join(ALL_LOCALES),
        help=f"Comma-separated locales (default: {','.join(ALL_LOCALES)})",
    )
    parser.add_argument(
        "--profiles",
        default=",".join(ALL_PROFILES),
        help=f"Comma-separated profiles (default: {','.join(ALL_PROFILES)})",
    )
    parser.add_argument("--jobs", type=int, default=2, help="Parallel apksim containers (default: 2)")
    parser.add_argument(
        "--image",
        default=DEFAULT_APKSIM_IMAGE,
        help=f"apksim Docker image (default: {DEFAULT_APKSIM_IMAGE})",
    )
    parser.add_argument("--no-optimize", action="store_true", help="Skip oxipng optimization")
    parser.add_argument(
        "--no-system-bars",
        action="store_true",
        help="Do not composite Android status bar and gesture navigation bar onto screenshots",
    )
    parser.add_argument(
        "--validate-only",
        action="store_true",
        help="Validate strings.xml and existing screenshot directories without launching Docker",
    )
    args = parser.parse_args(argv)

    locales = parse_csv(args.locales, ALL_LOCALES, "--locales")
    profiles = parse_csv(args.profiles, ALL_PROFILES, "--profiles")

    if args.validate_only:
        validate_existing(locales, profiles)
        return 0

    if not args.apk or not args.apk.is_file():
        parser.error("--apk must point to an existing APK file")
    if args.jobs < 1:
        parser.error("--jobs must be >= 1")
    if not shutil.which("docker"):
        print("ERROR: docker is required to run aglose/apksim", file=sys.stderr)
        return 2

    draw_bars = not args.no_system_bars
    if draw_bars:
        try:
            import PIL  # noqa: F401
        except ImportError:
            print(
                "ERROR: Pillow (python3-pil) is required to composite system bars; "
                "install it or pass --no-system-bars.",
                file=sys.stderr,
            )
            return 2

    apk_path = args.apk.resolve()
    jobs: list[tuple[str, DeviceTarget]] = []
    dirs_to_clean: set[pathlib.Path] = set()
    for locale in locales:
        for profile in profiles:
            for target in DEVICE_TARGETS[profile]:
                jobs.append((locale, target))
                dirs_to_clean.add(output_dir_for(REPO_ROOT, locale, target))

    # Remove stale PNGs once per output directory before launching parallel workers.
    for out_dir in sorted(dirs_to_clean):
        if out_dir.is_dir():
            for stale in out_dir.glob("*.png"):
                stale.unlink()

    optimize = not args.no_optimize
    if optimize and not shutil.which("oxipng"):
        print("NOTE: oxipng not found on PATH; skipping PNG optimization")
        optimize = False

    with concurrent.futures.ThreadPoolExecutor(max_workers=args.jobs) as pool:
        futures = {
            pool.submit(run_target, apk_path, args.image, locale, target, optimize, draw_bars): (locale, target.name)
            for locale, target in jobs
        }
        failures: list[tuple[str, str, Exception]] = []
        for future in concurrent.futures.as_completed(futures):
            locale, name = futures[future]
            try:
                future.result()
            except Exception as exc:
                failures.append((locale, name, exc))
                print(f"FAILED [{locale}] {name}: {exc}", file=sys.stderr)

    if failures:
        print(f"\n{len(failures)} screenshot job(s) failed.", file=sys.stderr)
        return 1

    print(f"\nCompleted {len(jobs)} screenshot job(s) successfully.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
