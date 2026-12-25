#!/usr/bin/env python3
"""Unit tests for scripts/generate-screenshots.py."""

from __future__ import annotations

import importlib.util
import pathlib
import socket
import struct
import sys
import tempfile
import unittest
import zlib
from fractions import Fraction

SCRIPT_PATH = pathlib.Path(__file__).resolve().parent / "generate-screenshots.py"
SPEC = importlib.util.spec_from_file_location("generate_screenshots", SCRIPT_PATH)
assert SPEC and SPEC.loader
gs = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = gs
SPEC.loader.exec_module(gs)


def make_png(width: int, height: int) -> bytes:
    def chunk(tag: bytes, data: bytes) -> bytes:
        crc = zlib.crc32(tag + data) & 0xFFFFFFFF
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", crc)

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    raw = b"".join(b"\x00" + (b"\x00\x00\x00" * width) for _ in range(height))
    return gs.PNG_SIGNATURE + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")


class GenerateScreenshotsTests(unittest.TestCase):
    def test_locale_strings_complete(self) -> None:
        for locale in gs.ALL_LOCALES:
            with self.subTest(locale=locale):
                strings = gs.load_locale_strings(locale)
                for key in gs.REQUIRED_STRING_KEYS:
                    self.assertIn(key, strings)
                    self.assertTrue(strings[key].strip(), f"{locale}:{key} is empty")

    def test_device_profiles_match_google_play_specs(self) -> None:
        expected_ratios = {
            "phone": Fraction(9, 16),
            "tablet-7in": Fraction(10, 16),
            "tablet-10in": Fraction(16, 10),
            "desktop": Fraction(16, 9),
            "foldable-1x1": Fraction(1, 1),
            "foldable-4x3": Fraction(4, 3),
            "foldable-10x16": Fraction(10, 16),
        }
        all_targets = [t for targets in gs.DEVICE_TARGETS.values() for t in targets]
        self.assertEqual({t.name for t in all_targets}, set(expected_ratios.keys()))

        for target in all_targets:
            with self.subTest(target=target.name):
                ratio = Fraction(target.width, target.height)
                self.assertEqual(ratio, expected_ratios[target.name])
                self.assertEqual(target.device_spec, f"{target.width}x{target.height}px@{target.dpi}dpi")
                self.assertEqual((target.width * 160) % target.dpi, 0)
                self.assertEqual((target.height * 160) % target.dpi, 0)
                if target.name == "desktop":
                    self.assertGreaterEqual(target.width, 1920)
                    self.assertLessEqual(target.width, 7680)
                else:
                    self.assertGreaterEqual(min(target.width, target.height), 320)
                    self.assertLessEqual(max(target.width, target.height), 3840)

    def test_output_paths_match_gpp_layout(self) -> None:
        root = pathlib.Path("/repo")
        self.assertEqual(
            gs.output_dir_for(root, "en-US", gs.DEVICE_TARGETS["phone"][0]),
            root / "app/src/main/play/listings/en-US/graphics/phone-screenshots",
        )
        self.assertEqual(
            gs.output_dir_for(root, "de-DE", gs.DEVICE_TARGETS["tablet-7in"][0]),
            root / "app/src/main/play/listings/de-DE/graphics/tablet-screenshots",
        )
        self.assertEqual(
            gs.output_dir_for(root, "en-US", gs.DEVICE_TARGETS["tablet-10in"][0]),
            root / "app/src/main/play/listings/en-US/graphics/large-tablet-screenshots",
        )
        self.assertEqual(
            gs.output_dir_for(root, "de-DE", gs.DEVICE_TARGETS["desktop"][0]),
            root / "docs/screenshots/de-DE/desktop",
        )
        for t in gs.DEVICE_TARGETS["foldable"]:
            self.assertEqual(
                gs.output_dir_for(root, "en-US", t),
                root / "docs/screenshots/en-US/foldable",
            )

    def test_verify_png_dimensions(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            png_path = pathlib.Path(tmp) / "ok.png"
            png_path.write_bytes(make_png(16, 9))
            self.assertEqual(gs.read_png_dimensions(png_path), (16, 9))
            gs.verify_png(png_path, 16, 9)

            with self.assertRaises(ValueError):
                gs.verify_png(png_path, 9, 16)

            bad_path = pathlib.Path(tmp) / "bad.png"
            bad_path.write_bytes(b"not a png")
            with self.assertRaises(ValueError):
                gs.read_png_dimensions(bad_path)

            empty_path = pathlib.Path(tmp) / "empty.png"
            empty_path.write_bytes(b"")
            with self.assertRaises(ValueError):
                gs.verify_png(empty_path, 1, 1)

    def test_node_center_formats(self) -> None:
        self.assertEqual(gs.node_center({"bounds": [10, 20, 50, 80]}), (30, 50))
        self.assertEqual(gs.node_center({"bounds": {"left": 0, "top": 10, "right": 100, "bottom": 30}}), (50, 20))
        self.assertEqual(gs.node_center({"bounds": {"x": 10, "y": 20, "width": 40, "height": 60}}), (30, 50))
        self.assertEqual(gs.node_center({"bounds": "[10,20][50,80]"}), (30, 50))
        self.assertIsNone(gs.node_center({}))

    def test_unescape_android_string(self) -> None:
        self.assertEqual(gs.unescape_android_string(r"Tap \'Edit\'"), "Tap 'Edit'")
        self.assertEqual(gs.unescape_android_string(r'"Hello\nWorld"'), "Hello\nWorld")

    def test_quit_ignores_immediate_eof(self) -> None:
        client_sock, server_sock = socket.socketpair()
        client = object.__new__(gs.ApksimClient)
        client.sock = client_sock
        client.reader = client_sock.makefile("r", encoding="utf-8", errors="replace", newline="\n")
        client.writer = client_sock.makefile("w", encoding="utf-8", newline="\n")
        try:
            server_sock.close()
            client.quit()
        finally:
            client.close()

    def test_composite_system_bars_light_and_dark(self) -> None:
        from PIL import Image

        for is_dark, bg in ((False, (245, 246, 250)), (True, (18, 20, 26))):
            with self.subTest(is_dark=is_dark), tempfile.TemporaryDirectory() as tmp:
                path = pathlib.Path(tmp) / "screen.png"
                Image.new("RGB", (1080, 1920), bg).save(path, format="PNG")
                gs.composite_system_bars(path, dpi=400, is_dark=is_dark, show_cellular=True)

                self.assertEqual(gs.read_png_dimensions(path), (1080, 1920))
                with Image.open(path) as img:
                    rgb = img.convert("RGB")
                    # Top 24 dp (60 px at 400dpi) should contain drawn status bar pixels
                    top_band = list(rgb.crop((0, 0, 1080, 60)).getdata())
                    self.assertTrue(any(px != bg for px in top_band), "status bar pixels not drawn")
                    # Bottom 24 dp should contain drawn gesture navigation pill
                    bot_band = list(rgb.crop((0, 1860, 1080, 1920)).getdata())
                    self.assertTrue(any(px != bg for px in bot_band), "navigation pill pixels not drawn")
                    # Middle area must stay untouched
                    mid_band = list(rgb.crop((0, 200, 1080, 1700)).getdata())
                    self.assertTrue(all(px == bg for px in mid_band), "middle pixels should be unchanged")


if __name__ == "__main__":
    unittest.main()
