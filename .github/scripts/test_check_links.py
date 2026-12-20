import tempfile
import unittest
from pathlib import Path

from check_links import check_link, destinations


class MarkdownLinksTest(unittest.TestCase):
    def test_markdown_links_and_code(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            page = root / "page.md"
            page.write_text("""# Раздел 1
# Раздел 1
[heading](#раздел-1-1)
[missing](#missing)
[encoded](%D1%84%D0%B0%D0%B9%D0%BB.md)
[with space](<file name.md> "title")
[external](https://example.invalid)
![preview](missing.png)
[reference]: page.md#раздел-1
`[inline](ignored.md)`
```sh
[example](ignored.md)
```
~~~~md
[example](ignored.md)
~~~~
""", encoding="utf-8")
            (root / "файл.md").touch()
            (root / "file name.md").touch()
            links = list(destinations(page))
            self.assertEqual(len(links), 7)
            for link in links:
                error = check_link(page, link, root)
                if link in {"#missing", "missing.png"}:
                    self.assertTrue(error)
                else:
                    self.assertFalse(error)
            self.assertTrue(check_link(page, "../missing.md", root))


if __name__ == "__main__":
    unittest.main()
