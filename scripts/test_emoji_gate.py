# SPDX-License-Identifier: GPL-3.0-or-later
"""Pin the shipped emoji gate wiring; no Android device or user data needed.

The reference Lua filter that used to live in `work/lua-sources/emoji_gate.lua` was
deleted in the 2026-12-08 release prune, so the byte-for-byte regression tests that
executed it went away with it. What still ships is the native `liyu_emoji_gate`
filter, and that mounting is what this file now guards: the retired `lua_filter`
must not come back, because nothing would read it at runtime any more.
"""

import unittest

from build_emoji_gate import SHARED


class EmojiGateMountTest(unittest.TestCase):
    def test_schema_mounts_the_native_gate_and_not_the_retired_lua_filter(self):
        """The Lua filter is retired; `liyu_emoji_gate` is what ships."""
        schema = (SHARED / "wanxiang.schema.yaml").read_text(encoding="utf-8")
        self.assertIn("- liyu_emoji_gate\n", schema)
        self.assertNotIn("lua_filter@*emoji_gate", schema)


if __name__ == "__main__":
    unittest.main()
