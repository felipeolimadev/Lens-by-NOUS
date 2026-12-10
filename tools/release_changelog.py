#!/usr/bin/env python3
"""Generate the release-specific Markdown and embed the same text in update.json."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

def api(path):
    return json.loads(subprocess.check_output(["gh", "api", path], text=True, timeout=45))

def sha_ok(value):
    return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{40}", value)

def subject(commit):
    msg = commit["commit"]["message"].splitlines()
    value = " ".join((msg[0] if msg else "(sem título)").split())[:240]
    value = re.sub(r"([\\\x60*_\[\]<>|])", r"\\\1", value)
    return "- " + value + " (" + commit["sha"][:7] + ")"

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
                lines += [subject(c) for c in commits] or ["Nenhum commit novo na comparação."]
                if result.get("total_commits", len(commits)) > len(commits):
                    lines += ["", "Lista parcial; consulte a comparação completa no GitHub."]
                lines += ["", f"Comparação: https://github.com/{repo}/compare/{base}...{sha}"]
            else:
                commits = api(f"repos/{repo}/commits?sha={sha}&per_page=10")
                lines += ["## Commits recentes", "", "Sem referência anterior verificável; não é uma comparação completa.", ""]
                lines += [subject(c) for c in commits]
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
