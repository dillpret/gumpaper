"""Tests of the quality check itself: `python3 -m unittest discover -s tools/quality`."""
import pathlib, sys, unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import quality as q


def found(rule="LongMethod", file="a/A.kt", name="draw", size=70, text="fun draw()", line=1):
    return q.Finding(rule, file, line, name, size, text, "")


class Comparing(unittest.TestCase):
    def test_the_same_problem_is_not_new_wherever_it_moves(self):
        self.assertEqual([], q.worse([found()], [found(line=90)]))
        self.assertEqual([], q.worse([found()], [found(file="b/B.kt")]))
        self.assertEqual([], q.worse([found()], [found(name="paint")]))

    def test_growing_fails_and_shrinking_passes(self):
        self.assertEqual(1, len(q.worse([found(size=70)], [found(size=71)])))
        self.assertEqual([], q.worse([found(size=70)], [found(size=69)]))

    def test_a_second_one_is_new(self):
        self.assertEqual(1, len(q.worse([found()], [found(), found(file="b/B.kt")])))

    def test_a_small_one_does_not_excuse_a_big_one_of_the_same_name(self):
        before = [found(size=300), found(file="b/B.kt", size=61)]
        self.assertEqual([found(file="b/B.kt", size=62)], q.worse(before, [found(size=300), found(file="b/B.kt", size=62)]))

    def test_problems_without_a_name_are_counted_in_their_file(self):
        a, b = found("SwallowedException", name="", size=0, text="one"), found("SwallowedException", name="", size=0, text="two")
        self.assertEqual([], q.worse([a], [b]))
        self.assertEqual(1, len(q.worse([a], [a, b])))
        self.assertEqual(1, len(q.worse([a], [b._replace(file="b/B.kt")])))


class OwnChecks(unittest.TestCase):
    def run_check(self, check, file, code):
        return [f.line for f in check(file, q.without_comments(code), code)]

    def test_list_positions_in_saved_data(self):
        for code in ("o.writeByte(space.ordinal)", "Space.entries[i.read()]", "Kind.values()[n]", "Kind.entries.getOrNull(n)", "ids.map(Kind::ordinal)"):
            self.assertEqual([1], self.run_check(q.list_positions, "store/src/main/kotlin/A.kt", code), code)
        for code in ("// never the ordinal", "entries[i].heading", "Kind.entries.first { it.code == n }"):
            self.assertEqual([], self.run_check(q.list_positions, "store/src/main/kotlin/A.kt", code), code)

    def test_in_a_screen_only_a_position_that_is_saved_counts(self):
        file = "app/src/main/kotlin/app/gumpaper/app/bag/A.kt"
        self.assertEqual([], self.run_check(q.list_positions, file, "COLOURS[g.ordinal % 4]"))
        self.assertEqual([1], self.run_check(q.list_positions, file, 'graph.saveMeta("k", kind.ordinal.toString())'))

    def test_silent_failures(self):
        for code in ("runCatching { a() }.getOrNull()", "runCatching { a() }", "post { runCatching { a() } }", "val x = runCatching {\n b { c }\n}.getOrDefault(1)"):
            self.assertEqual([1], self.run_check(q.silent_failures, "A.kt", code), code)
        for code in ("val r = runCatching { a() }", "runCatching { a() }.onFailure { log(it) }.getOrNull()", "// expected: it may be gone\nrunCatching { a() }"):
            self.assertEqual([], self.run_check(q.silent_failures, "A.kt", code), code)

    def test_switching_a_check_off_is_found(self):
        for code in ('@Suppress("LongMethod")', '@file:Suppress("UNUSED", "detekt.LargeClass")', '@Suppress("all")', '@SuppressWarnings("complexity")'):
            self.assertEqual([1], self.run_check(q.switched_off, "A.kt", code), code)
        self.assertEqual([], self.run_check(q.switched_off, "A.kt", '@Suppress("DEPRECATION")'))

    def test_file_size_leaves_out_comments_and_counts_long_lines_in_full(self):
        self.assertEqual(1, q.file_size(q.without_comments("import a.b\n\n/* one\n two */\n// three\nval url = \"https://x\"")))
        self.assertEqual(3, q.file_size("x" * (2 * q.LINE_WIDTH + 1)))


class Links(unittest.TestCase):
    ORDER = q.package_order("# from the bottom up\nsurface  paper\n\nbag  the bag\nstudy  the study screen\n")

    def wrong(self, *links):
        return [f.name for f in q.wrong_links({l: ("f", 1) for l in links}, self.ORDER)]

    def test_a_package_uses_only_the_ones_below_it(self):
        self.assertEqual([], self.wrong(("study", "bag"), ("study", "surface"), ("bag", "surface")))
        self.assertEqual(["bag -> study", "surface -> bag"], self.wrong(("bag", "study"), ("surface", "bag"), ("study", "bag")))

    def test_a_new_package_needs_a_place(self):
        self.assertEqual(["ruler -> surface"], self.wrong(("ruler", "surface")))

    def test_every_package_of_the_app_has_a_place(self):
        order = q.package_order((q.HERE / "package-order.txt").read_text(encoding="utf-8"))
        packages = {p.name for p in (q.ROOT / q.APP).iterdir() if p.is_dir()} | {"(top)"}
        self.assertEqual(packages, set(order))

    def test_links_are_read_from_the_code(self):
        code = "package app.gumpaper.app.bag\nimport app.gumpaper.app.Ui\nimport app.gumpaper.app.study.Desk\nimport app.gumpaper.app.bag.Bag\n// app.gumpaper.app.guide.X"
        self.assertEqual({("bag", "(top)"), ("bag", "study")}, set(q.app_links({q.APP + "bag/A.kt": code})))


if __name__ == "__main__":
    unittest.main()
