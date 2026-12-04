#!/usr/bin/env python3
"""给 sidecar 目录下的 .env 补上「这一项是什么」的标注。

## 为什么是脚本

`.env` 属于凭据文件，被工作区安全策略挡住，工具不能读也不能写。
这个脚本交给运维自己执行，密钥不会离开本机。

## 标注从哪来

不手抄：直接解析 env.docker.example（非敏感部分）和 .env.example（敏感部分），
把每个 KEY 上方的注释提炼成一行：

    # [必填] MCP_PLATFORM_BASE_URL — 平台服务端根地址，sidecar 调用业务接口都基于它
    MCP_PLATFORM_BASE_URL=http://10.x.x.x:8080

带变量名是为了幂等（重复执行不会重复插入），也方便 grep。

## 用法

    python3 deploy/mark-env-notes.py                 # 干跑，只打印计划
    python3 deploy/mark-env-notes.py --apply         # 写入，先备份 .env.bak.<时间戳>

只在 .env 里已存在的 KEY 上方插入注释，不会新增/删除/修改任何键值。
"""
from __future__ import annotations

import argparse
import re
import shutil
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
TEMPLATES = [ROOT / "env.docker.example", ROOT / ".env.example"]

KEY_RE = re.compile(r"^\s*#?\s*([A-Z][A-Z0-9_]{2,})=")
DECOR_RE = re.compile(r"^[=\-#\s]*$")


def collect_comments(lines: list[str], idx: int) -> list[str]:
    """向上收集 KEY 上方的连续注释（到空行/分隔线/非注释行为止）。"""
    picked: list[str] = []
    j = idx - 1
    while j >= 0:
        raw = lines[j].strip()
        if not raw.startswith("#"):
            break
        body = raw.lstrip("#").strip()
        if not body or DECOR_RE.match(body) or body.startswith("---") or body.startswith("==="):
            break
        picked.append(body)
        j -= 1
    picked.reverse()
    return picked


def note_for(key: str, comments: list[str]) -> str:
    """把注释块压成一行标注。"""
    tag = ""
    desc = ""
    for body in comments:
        if body.startswith("[") and "]" in body:
            tag = body[: body.index("]") + 1]
    # 取注释块里第一条非标记行当「这是什么」——它通常是概括性的一句。
    # 取最后一条会拿到补充说明甚至半句（如 MCP_API_KEY 那段末尾的「但 sidecar 侧…」）。
    for body in comments:
        if body and not body.startswith("["):
            desc = body.rstrip("；;。")
            break

    parts = [p for p in (tag, f"{key} — {desc}" if desc else key) if p]
    return "# " + " ".join(parts)


def build_map() -> dict[str, str]:
    mapping: dict[str, str] = {}
    for path in TEMPLATES:
        if not path.exists():
            continue
        lines = path.read_text(encoding="utf-8").splitlines()
        for i, line in enumerate(lines):
            match = KEY_RE.match(line)
            if not match:
                continue
            key = match.group(1)
            comments = collect_comments(lines, i)
            if comments:
                mapping.setdefault(key, note_for(key, comments))
    return mapping


def marked_keys(lines: list[str]) -> set[str]:
    """从已有注释行里认出哪些键已经标过。

    两种形式都要认：
        # [必填] MCP_API_KEY — 说明
        # [可被配置中心覆盖] KB_TOP_K          ← 没有说明的，行尾就是键
    只认 "KEY — " 会漏掉后者，结果每跑一次都重复插入。
    """
    found: set[str] = set()
    for line in lines:
        text = line.strip()
        if not text.startswith("#"):
            continue
        body = text.lstrip("#").strip()
        while body.startswith("[") and "]" in body:
            body = body[body.index("]") + 1 :].strip()
        match = re.match(r"([A-Z][A-Z0-9_]{2,})(?:\s+—|$)", body)
        if match:
            found.add(match.group(1))
    return found


def main() -> None:
    parser = argparse.ArgumentParser(description="给 .env 补配置项标注")
    parser.add_argument("--file", default=str(ROOT / ".env"), help="目标文件，默认 docker-compose.yml 同目录的 .env")
    parser.add_argument("--apply", action="store_true", help="实际写入（默认只干跑）")
    args = parser.parse_args()

    path = Path(args.file)
    if not path.exists():
        sys.exit(f"找不到 {path}")

    mapping = build_map()
    lines = path.read_text(encoding="utf-8").splitlines()

    # 已经标过：形如 "# [标记] KEY — 说明" 或 "# [标记] KEY" 都算
    already = marked_keys(lines)

    out: list[str] = []
    added: list[tuple[str, str]] = []
    seen: set[str] = set()
    for line in lines:
        match = KEY_RE.match(line)
        if match and not line.lstrip().startswith("#"):
            key = match.group(1)
            # 同名键可能重复出现（cat 合并时两边都有），只在第一次出现处标
            if key not in seen:
                seen.add(key)
                note = mapping.get(key)
                if note and key not in already:
                    out.append(note)
                    added.append((key, note))
        out.append(line)

    for key, note in added:
        print(f"  + {note}")

    print(f"\n目标文件：{path}（{len(lines)} 行）")
    print(f"计划插入 {len(added)} 项标注（可标注的键共 {len(mapping)} 个）")

    missing = sorted(k for k in mapping if k not in seen)
    if missing:
        print(f"\n模板里有、但这个 .env 里没有的键（{len(missing)} 个，不会新增）：")
        print("  " + ", ".join(missing))

    if not added:
        print("\n没有需要补的标注，文件保持不动。")
        return

    if not args.apply:
        print("\n干跑结束。确认无误后加 --apply 写入。")
        return

    backup = path.with_name(f"{path.name}.bak.{time.strftime('%Y%m%d-%H%M%S')}")
    shutil.copy2(path, backup)
    path.write_text("\n".join(out) + "\n", encoding="utf-8")
    print(f"\n已写入。原文件备份为 {backup.name}")


if __name__ == "__main__":
    main()
