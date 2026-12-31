#!/usr/bin/env python3
"""CI のレポートを作る。Markdown を標準出力（Job Summary 用）に、CSS を埋め込んだ単一の HTML をファイルに出す。

  report.py tests  <out.html>   : **/target/surefire-reports/TEST-*.xml
  report.py jacoco <out.html>   : **/target/site/jacoco/jacoco.xml（分岐カバレッジの低いクラスと未カバー分岐の行）
  report.py pit    <out.html>   : **/target/pit-reports/mutations.xml（生き残った変異の一覧。A/B/C の分類は人が付ける）
"""
import glob
import html
import sys
import xml.etree.ElementTree as ET

CSS = """body{font-family:system-ui,sans-serif;margin:1.5rem;color:#1f2328}
table{border-collapse:collapse;margin:.5rem 0 1.5rem}th,td{border:1px solid #d0d7de;padding:.25rem .5rem;text-align:left}
th{background:#f6f8fa}.ng{color:#cf222e;font-weight:bold}.ok{color:#1a7f37}pre{background:#f6f8fa;padding:.5rem;white-space:pre-wrap}"""


def page(title, body):
    return (f"<!doctype html><html lang='ja'><meta charset='utf-8'><title>{html.escape(title)}</title>"
            f"<style>{CSS}</style><body><h1>{html.escape(title)}</h1>{body}</body></html>")


def table(headers, rows):
    head = "".join(f"<th>{html.escape(str(h))}</th>" for h in headers)
    body = "".join("<tr>" + "".join(f"<td>{c}</td>" for c in r) + "</tr>" for r in rows)
    return f"<table><tr>{head}</tr>{body}</table>"


def md_table(headers, rows):
    out = ["| " + " | ".join(headers) + " |", "|" + "---|" * len(headers)]
    out += ["| " + " | ".join(str(c).replace("|", "\\|") for c in r) + " |" for r in rows]
    return "\n".join(out)


def module_of(path):
    return path.replace("\\", "/").split("/target/")[0].split("/")[-1]


def tests(out):
    rows, failures = [], []
    total = {"tests": 0, "failures": 0, "errors": 0, "skipped": 0}
    per_module = {}
    for f in sorted(glob.glob("**/target/surefire-reports/TEST-*.xml", recursive=True)):
        suite = ET.parse(f).getroot()
        counts = {k: int(suite.get(k, 0)) for k in total}
        mod = per_module.setdefault(module_of(f), dict.fromkeys(total, 0))
        for k in total:
            total[k] += counts[k]
            mod[k] += counts[k]
        rows.append([html.escape(suite.get("name")), counts["tests"], counts["failures"], counts["errors"],
                     counts["skipped"], suite.get("time")])
        for case in suite.iter("testcase"):
            for kind in ("failure", "error"):
                node = case.find(kind)
                if node is not None:
                    failures.append((suite.get("name"), case.get("name"), kind, (node.get("message") or "")[:500]))
    passed = total["tests"] - total["failures"] - total["errors"] - total["skipped"]
    status = "成功" if total["failures"] + total["errors"] == 0 and total["tests"] > 0 else "失敗"
    md = [f"## テスト結果: {status}",
          f"成功 {passed} / 失敗 {total['failures']} / エラー {total['errors']} / スキップ {total['skipped']}（合計 {total['tests']}）", "",
          md_table(["モジュール", "合計", "失敗", "エラー", "スキップ"],
                   [[m, c["tests"], c["failures"], c["errors"], c["skipped"]] for m, c in sorted(per_module.items())])]
    if failures:
        md += ["", "### 失敗した試験", md_table(["クラス", "試験", "種類", "内容"],
                                              [[s, n, k, m.replace("\n", " ")[:200]] for s, n, k, m in failures])]
    body = (f"<p class='{'ok' if status == '成功' else 'ng'}'>{status}: 成功 {passed} / 失敗 {total['failures']} / "
            f"エラー {total['errors']} / スキップ {total['skipped']}（合計 {total['tests']}）</p>"
            + table(["クラス", "合計", "失敗", "エラー", "スキップ", "秒"], rows))
    if failures:
        body += "<h2>失敗した試験</h2>" + "".join(
            f"<h3>{html.escape(s)} — {html.escape(n)}（{k}）</h3><pre>{html.escape(m)}</pre>" for s, n, k, m in failures)
    write(out, page("テスト結果", body))
    print("\n".join(md))
    return 0 if status == "成功" else 1


def pct(covered, missed):
    total = covered + missed
    return 100.0 * covered / total if total else 100.0


def jacoco(out):
    classes, uncovered = [], []
    totals = {"LINE": [0, 0], "BRANCH": [0, 0]}
    for f in sorted(glob.glob("**/target/site/jacoco/jacoco.xml", recursive=True)):
        mod = module_of(f)
        root = ET.parse(f).getroot()
        for c in root.findall("counter"):
            if c.get("type") in totals:
                totals[c.get("type")][0] += int(c.get("covered"))
                totals[c.get("type")][1] += int(c.get("missed"))
        for pkg in root.findall("package"):
            for cls in pkg.findall("class"):
                br = next((c for c in cls.findall("counter") if c.get("type") == "BRANCH"), None)
                if br is not None:
                    cov, mis = int(br.get("covered")), int(br.get("missed"))
                    classes.append((pct(cov, mis), mod, cls.get("name").replace("/", "."), cov, mis))
            for src in pkg.findall("sourcefile"):
                for line in src.findall("line"):
                    if int(line.get("mb", 0)) > 0:
                        uncovered.append((mod, pkg.get("name").replace("/", ".") + "." + src.get("name"),
                                          int(line.get("nr")), int(line.get("mb")), int(line.get("cb"))))
    classes.sort()
    line_p, br_p = pct(*totals["LINE"]), pct(*totals["BRANCH"])
    low = [c for c in classes if c[4] > 0]
    md = ["## カバレッジ（JaCoCo）", f"行 {line_p:.1f}% / 分岐 {br_p:.1f}%", "",
          "### 分岐カバレッジが低いクラス（未カバー分岐があるもの・低い順に最大 10）"]
    md.append(md_table(["分岐%", "モジュール", "クラス", "カバー", "未カバー"],
                       [[f"{p:.0f}", m, n, c, x] for p, m, n, c, x in low[:10]]) if low else "なし")
    md += ["", "### 未カバー分岐の箇所（最大 20。要テスト追加か許容かを判断する）"]
    md.append(md_table(["モジュール", "ファイル", "行", "未カバー分岐", "カバー済み分岐"],
                       [list(u) for u in uncovered[:20]]) if uncovered else "なし")
    body = (f"<p>行 {line_p:.1f}% / 分岐 {br_p:.1f}%</p><h2>クラスごとの分岐カバレッジ（低い順）</h2>"
            + table(["分岐%", "モジュール", "クラス", "カバー", "未カバー"],
                    [[f"{p:.0f}", m, html.escape(n), c, x] for p, m, n, c, x in classes])
            + "<h2>未カバー分岐の箇所</h2>"
            + table(["モジュール", "ファイル", "行", "未カバー分岐", "カバー済み分岐"],
                    [[m, html.escape(f), n, mb, cb] for m, f, n, mb, cb in uncovered]))
    write(out, page("カバレッジ（JaCoCo）", body))
    print("\n".join(md))
    return 0


def pit(out):
    files = glob.glob("**/target/pit-reports/mutations.xml", recursive=True)
    status_count, survivors = {}, []
    for f in files:
        for m in ET.parse(f).getroot().findall("mutation"):
            st = m.get("status")
            status_count[st] = status_count.get(st, 0) + 1
            if st in ("SURVIVED", "NO_COVERAGE"):
                survivors.append((st, m.findtext("mutatedClass"), m.findtext("mutatedMethod"),
                                  m.findtext("lineNumber"), (m.findtext("mutator") or "").split(".")[-1],
                                  m.findtext("description") or ""))
    total = sum(status_count.values())
    killed = status_count.get("KILLED", 0) + status_count.get("TIMED_OUT", 0)
    score = 100.0 * killed / total if total else 0.0
    md = ["## ミューテーション（PIT）", f"変異 {total} / 検出 {killed}（{score:.1f}%） / "
          + " / ".join(f"{k} {v}" for k, v in sorted(status_count.items())), "",
          "生き残った変異は、A=試験を足す / B=等価変異（直せない）/ C=許容 を人が分類する（分類は試験を弱めて通す方向に使わない）。"]
    if survivors:
        md.append(md_table(["状態", "クラス", "メソッド", "行", "変異", "内容", "分類"],
                           [list(s) + ["要判定"] for s in survivors[:30]]))
    body = (f"<p>変異 {total} / 検出 {killed}（{score:.1f}%）</p>"
            + table(["状態", "件数"], sorted(status_count.items()))
            + "<h2>生き残った変異</h2>"
            + table(["状態", "クラス", "メソッド", "行", "変異", "内容", "分類（A/B/C）"],
                    [[html.escape(str(x)) for x in s] + ["要判定"] for s in survivors]))
    write(out, page("ミューテーション（PIT）", body))
    print("\n".join(md))
    return 0 if files else 1


def write(path, content):
    with open(path, "w", encoding="utf-8") as f:
        f.write(content)


if __name__ == "__main__":
    kind, out = sys.argv[1], sys.argv[2]
    sys.exit({"tests": tests, "jacoco": jacoco, "pit": pit}[kind](out))
