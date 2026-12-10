#!/usr/bin/env python3
"""Generate the release-specific Markdown and embed the same text in update.json."""
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

def api(path):
    return json.loads(subprocess.check_output(["gh", "api", path], text=True, timeout=45, stderr=subprocess.PIPE))

def sha_ok(value):
    return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{40}", value)

def subject(commit):
    msg = commit["commit"]["message"].splitlines()
    value = " ".join((msg[0] if msg else "(sem título)").split())[:240]
    value = re.sub(r"([\\\x60*_\[\]<>|])", r"\\\1", value)
    return "- " + value + " (" + commit["sha"][:7] + ")"


CATEGORIES = ("Novidades", "Melhorias", "Correções", "Design", "Desempenho", "Problemas conhecidos")
MARKER = "<!-- NOUS-CHANGELOG-ENTRIES -->"
ENTRY = re.compile(r"^- \[([a-z0-9][a-z0-9-]{0,79})\] \[([^\]]+)\] \*\*([^*]+):\*\* (.+)$")

def entries(raw, channel):
    """Read only the append-only NOUS section; keep existing human history intact."""
    if MARKER not in raw:
        return {}
    result = {}
    for line in raw.split(MARKER, 1)[1].splitlines():
        match = ENTRY.fullmatch(line.strip())
        if not match:
            continue
        key, branch, category, description = match.groups()
        if branch != channel or category not in CATEGORIES:
            continue
        if key in result:
            raise ValueError("Duplicate changelog ID: " + key)
        result[key] = (category, description.strip())
    return result

def read_entries(repo, sha, channel):
    try:
        obj = api(f"repos/{repo}/contents/CHANGELOG.md?ref={sha}")
    except subprocess.CalledProcessError as e:
        if "HTTP 404" in (e.stderr or ""):
            return {}
        raise
    return entries(base64.b64decode(obj["content"]).decode("utf-8"), channel)

def hybrid_lines(repo, sha, base, channel, commits):
    """Explicit commit trailers link notes; unlinked commits remain visible."""
    current = read_entries(repo, sha, channel)
    previous = read_entries(repo, base, channel) if sha_ok(base) else {}
    delta = {key: val for key, val in current.items() if key not in previous or previous[key] != val}
    lines = []
    if delta:
        for category in CATEGORIES:
            descriptions = [description for cat, description in delta.values() if cat == category]
            if descriptions:
                lines += ["## " + category, ""] + ["- " + value for value in descriptions] + [""]
    fallback = []
    for commit in commits:
        linked = re.findall(r"(?im)^Changelog:\s*([a-z0-9][a-z0-9-]{0,79})\s*$", commit["commit"]["message"])
        if not linked or not all(key in delta for key in linked):
            fallback.append(subject(commit))
    if fallback:
        lines += ["## Outros commits (registro automático)", ""] + fallback + [""]
    if not delta and not fallback:
        lines += ["Nenhuma alteração nova registrada.", ""]
    return lines


def generate(out, tag, sha, repo):
    manifest = out / "update.json"
    data = json.loads(manifest.read_text())
    previous = out / "previous" / "update.json"
    old = json.loads(previous.read_text()) if previous.is_file() else {}
    if old.get("versionCode") == data["versionCode"] and old.get("sha256") == data["sha256"] and old.get("sourceCommit") == sha and old.get("changelog"):
        text = old["changelog"]
    else:
        base = old.get("sourceCommit")
        if old and not sha_ok(base):
            try:
                base = api(f"repos/{repo}/git/ref/tags/{tag}")["object"]["sha"]
            except (subprocess.SubprocessError, ValueError, KeyError):
                base = None
        lines = [f"# {data['appName']} — {data['versionName']}", "", f"Canal: {data['channel']}", f"Commit: {sha}", ""]
        try:
            if sha_ok(base) and base == sha:
                lines += ["## Alterações", "", "Nenhuma alteração de código desde a publicação anterior (nova compilação)."]
            elif sha_ok(base):
                result = api(f"repos/{repo}/compare/{base}...{sha}?per_page=100")
                commits = result["commits"]
                lines += ["## Alterações desde a publicação anterior", ""]
                if result.get("status") in ("diverged", "behind"):
                    lines += ["Histórico divergente: a lista representa os commits do lado atual da comparação.", ""]
                try:
                    lines += hybrid_lines(repo, sha, base, data["channel"], commits)
                except (subprocess.SubprocessError, ValueError, KeyError, TypeError):
                    lines += ["Registro manual indisponível; histórico automático:", ""] + [subject(c) for c in commits]
                if result.get("total_commits", len(commits)) > len(commits):
                    lines += ["", "Lista parcial; consulte a comparação completa no GitHub."]
                lines += ["", f"Comparação: https://github.com/{repo}/compare/{base}...{sha}"]
            else:
                commits = api(f"repos/{repo}/commits?sha={sha}&per_page=10")
                lines += ["## Commits recentes", "", "Sem referência anterior verificável; não é uma comparação completa.", ""]
                try:
                    lines += hybrid_lines(repo, sha, None, data["channel"], commits)
                except (subprocess.SubprocessError, ValueError, KeyError, TypeError):
                    lines += ["Registro manual indisponível; histórico automático:", ""] + [subject(c) for c in commits]
        except (subprocess.SubprocessError, ValueError, KeyError, TypeError):
            lines += ["Não foi possível consultar o histórico nesta compilação. Veja o commit e o workflow no GitHub."]
        text = "\n".join(lines).strip() + "\n"
        if len(text) > 12000:
            text = text[:11700].rsplit("\n", 1)[0] + "\n\nLista limitada; consulte o histórico no GitHub.\n"
    raw = text.encode("utf-8")
    (out / "CHANGELOG.md").write_bytes(raw)
    data.update(sourceCommit=sha, changelog=text, changelogSha256=hashlib.sha256(raw).hexdigest())
    manifest.write_text(json.dumps(data, indent=2, ensure_ascii=False)+"\n", encoding="utf-8")
    with (out / "notes.md").open("a", encoding="utf-8") as notes:
        notes.write("\n---\n\n"+text)

if __name__ == "__main__":
    out, tag, sha = Path(sys.argv[1]), sys.argv[2], sys.argv[3]
    assert sha_ok(sha)
    generate(out, tag, sha, os.environ["GITHUB_REPOSITORY"])
