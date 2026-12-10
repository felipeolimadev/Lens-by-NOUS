import unittest
from unittest.mock import patch
import release_changelog as rc

class HybridTest(unittest.TestCase):
    def test_channel_filter_and_fallback(self):
        raw = rc.MARKER + "\n- [abc] [main] **Correções:** Corrige erro\n- [lab] [lens-next/raw-first] **Design:** Tela experimental\n"
        self.assertEqual(rc.entries(raw, "main"), {"abc": ("Correções", "Corrige erro")})
        commits = [{"sha": "a"*40, "commit": {"message": "Fix\n\nChangelog: abc"}}, {"sha": "b"*40, "commit": {"message": "Unlinked change"}}]
        with patch.object(rc, "read_entries", side_effect=[rc.entries(raw,"main"), {}]):
            lines = "\n".join(rc.hybrid_lines("a/b", "c"*40, "d"*40, "main", commits))
        self.assertIn("## Correções", lines)
        self.assertIn("Corrige erro", lines)
        self.assertIn("Unlinked change", lines)
        self.assertNotIn("Tela experimental", lines)
        self.assertNotIn("- Fix (", lines)

    def test_previously_published_entry_not_repeated(self):
        old = {"abc": ("Correções", "Corrige erro")}
        with patch.object(rc, "read_entries", side_effect=[old, old]):
            lines = rc.hybrid_lines("a/b", "a"*40, "b"*40, "main", [])
        self.assertNotIn("- Corrige erro", lines)

    def test_duplicate_id(self):
        raw = rc.MARKER + "\n- [abc] [main] **Design:** A\n- [abc] [main] **Design:** B\n"
        with self.assertRaises(ValueError):
            rc.entries(raw, "main")

if __name__ == "__main__":
    unittest.main()
