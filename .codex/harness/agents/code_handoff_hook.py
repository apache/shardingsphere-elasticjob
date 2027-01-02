#!/usr/bin/env python3

# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements. See the NOTICE file distributed with
# this work for additional information regarding copyright ownership.
# The ASF licenses this file to You under the Apache License, Version 2.0
# (the "License"); you may not use this file except in compliance with
# the License. You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

"""Ask for a verification note after an agent changes repository code. Enabled only by copying `.codex/config.toml.example`."""

from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from typing import Any

PATCH_FILE_PATTERN = re.compile(r"^\*\*\* (?:(?:Add|Delete|Update) File|Move to): (.+)$", re.MULTILINE)
SNAPSHOT_TOOL_NAMES = frozenset({"Bash", "apply_patch", "exec_command", "write_stdin"})
DOCUMENT_SUFFIXES = frozenset({".adoc", ".md", ".rst"})
# One line which names what was checked, or what the user has to do before the work can go on.
NOTE_PATTERN = re.compile(r"^[ \t]*(?:[-*#]+[ \t]+)?\**(?:Verification|Required User Action):\**[ \t]*\S", re.IGNORECASE | re.MULTILINE)


def process_event(event: dict[str, Any], state_directory: Path) -> dict[str, str]:
    """Process one Codex hook event."""
    event_name = event.get("hook_event_name")
    if "PreToolUse" == event_name:
        _record_pre_tool_state(event, state_directory)
    elif "PostToolUse" == event_name:
        _record_tool_change(event, state_directory)
    elif "Stop" == event_name:
        marker_path = _marker_path(event, state_directory)
        if not marker_path.exists():
            return {}
        message = event.get("last_assistant_message")
        if isinstance(message, str) and NOTE_PATTERN.search(message):
            marker_path.unlink()
            return {}
        return {
            "decision": "block",
            "reason": "Code changed. Add a `Verification:` line which names what was checked, or a `Required User Action:` line.",
        }
    return {}


def _record_pre_tool_state(event: dict[str, Any], state_directory: Path) -> None:
    if event.get("tool_name") not in SNAPSHOT_TOOL_NAMES:
        return
    snapshot_path = _snapshot_path(event, state_directory)
    snapshot_path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    snapshot = _repository_snapshot(event)
    snapshot_path.write_text(json.dumps(snapshot), encoding="utf-8")


def _record_tool_change(event: dict[str, Any], state_directory: Path) -> None:
    if event.get("tool_name") not in SNAPSHOT_TOOL_NAMES:
        return
    snapshot_path = _snapshot_path(event, state_directory)
    try:
        before = json.loads(snapshot_path.read_text(encoding="utf-8"))
    except (OSError, TypeError, ValueError, json.JSONDecodeError):
        _mark_pending(event, state_directory)
        return
    finally:
        snapshot_path.unlink(missing_ok=True)
    after = _repository_snapshot(event)
    if not isinstance(before, dict) or after is None or before.get("root") != after.get("root"):
        _mark_pending(event, state_directory)
        return
    before_files = before.get("files", {})
    after_files = after.get("files", {})
    if not isinstance(before_files, dict) or not isinstance(after_files, dict):
        _mark_pending(event, state_directory)
        return
    for path in before_files.keys() - after_files.keys():
        after_files[path] = _path_digest(Path(path))
    changed_paths = {
        each for each in before_files.keys() | after_files.keys()
        if before_files.get(each) != after_files.get(each)
    }
    if any(Path(path).suffix.lower() not in DOCUMENT_SUFFIXES for path in changed_paths):
        _mark_pending(event, state_directory)


def _mark_pending(event: dict[str, Any], state_directory: Path) -> None:
    marker_path = _marker_path(event, state_directory)
    marker_path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    marker_path.touch()


def _marker_path(event: dict[str, Any], state_directory: Path) -> Path:
    session_id = event.get("session_id")
    if not isinstance(session_id, str) or not session_id:
        raise ValueError("Codex hook input is missing session_id")
    marker_name = hashlib.sha256(session_id.encode("utf-8")).hexdigest()
    return state_directory / f"{marker_name}.pending"


def _snapshot_path(event: dict[str, Any], state_directory: Path) -> Path:
    tool_use_id = event.get("tool_use_id")
    if not isinstance(tool_use_id, str) or not tool_use_id:
        raise ValueError("Codex hook input is missing tool_use_id")
    session_name = _marker_path(event, state_directory).stem
    tool_name = hashlib.sha256(tool_use_id.encode("utf-8")).hexdigest()
    return state_directory / f"{session_name}.{tool_name}.before.json"


def _repository_snapshot(event: dict[str, Any]) -> dict[str, Any] | None:
    cwd = event.get("cwd")
    base_directory = Path(cwd) if isinstance(cwd, str) and cwd else None
    tool_input = event.get("tool_input")
    workdir = tool_input.get("workdir") if isinstance(tool_input, dict) else None
    if isinstance(workdir, str) and workdir:
        directory = Path(workdir)
        if not directory.is_absolute():
            directory = (base_directory or Path(os.getcwd())) / directory
    else:
        directory = base_directory or Path(os.getcwd())
    root_result = _run_git(directory, "rev-parse", "--show-toplevel")
    if root_result is None:
        selected = directory.resolve()
        if any((parent / ".git").exists() for parent in (selected, *selected.parents)):
            return None
    if root_result is None and base_directory is not None and directory != base_directory:
        root_result = _run_git(base_directory, "rev-parse", "--show-toplevel")
    root = None
    files = {}
    if root_result is not None:
        line_ending = b"\r\n" if os.name == "nt" and root_result.endswith(b"\r\n") else b"\n"
        root = Path(root_result.removesuffix(line_ending).decode("utf-8", errors="surrogateescape")).resolve()
        status = _run_git(root, "status", "--porcelain=v1", "-z", "--untracked-files=all")
        if status is None:
            return None
        files = {str(root / path): _path_digest(root / path) for path in _status_entries(status)}
    if "apply_patch" == event.get("tool_name") and isinstance(tool_input, dict):
        patch = tool_input.get("command") or tool_input.get("patch")
        if isinstance(patch, str):
            targets = set()
            for path in PATCH_FILE_PATTERN.findall(patch):
                target = Path(path)
                if not target.is_absolute():
                    target = directory / target
                target = target.parent.resolve() / target.name
                targets.add(target)
                if target.is_symlink():
                    targets.add(target.resolve())
            listed_paths = _git_listed_paths(targets, root)
            if listed_paths is None:
                return None
            for target in listed_paths:
                files[str(target)] = _path_digest(target)
    return {"root": str(root) if root is not None else None, "files": files}


def _git_listed_paths(paths: set[Path], root: Path | None) -> set[Path] | None:
    roots = {root: root} if root is not None else {}
    try:
        repositories = {_path_git_root(path, roots) for path in paths}
    except RuntimeError:
        return None
    repositories.discard(None)
    listed = set()
    for repository in repositories:
        result = _run_git(repository, "ls-files", "--cached", "--others", "--exclude-standard", "--full-name", "-z")
        if result is None:
            return None
        listed_paths = (repository / os.fsdecode(path) for path in result.split(b"\0") if path)
        listed.update(paths.intersection(listed_paths))
    return listed


def _path_git_root(path: Path, roots: dict[Path, Path | None]) -> Path | None:
    pending = []
    for directory in path.parents:
        if directory in roots:
            root = roots[directory]
            break
        pending.append(directory)
        if (directory / ".git").exists():
            result = _run_git(directory, "rev-parse", "--show-toplevel")
            if result is None:
                raise RuntimeError("Unable to inspect declared Git repository")
            line_ending = b"\r\n" if os.name == "nt" and result.endswith(b"\r\n") else b"\n"
            root = Path(result.removesuffix(line_ending).decode("utf-8", errors="surrogateescape")).resolve()
            break
    else:
        root = None
    roots.update(dict.fromkeys(pending, root))
    return root


def _run_git(cwd: Path, *arguments: str, input_data: bytes | None = None) -> bytes | None:
    try:
        result = subprocess.run(
            ["git", "-C", str(cwd), *arguments], check=False, stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL, timeout=3, input=input_data,
        )
    except (OSError, subprocess.TimeoutExpired):
        return None
    return result.stdout if 0 == result.returncode else None


def _status_entries(status: bytes) -> dict[str, str]:
    records = status.split(b"\0")
    result: dict[str, str] = {}
    index = 0
    while index < len(records):
        record = records[index]
        index += 1
        if len(record) < 4:
            continue
        state = record[:2].decode("ascii", errors="replace")
        path = record[3:].decode("utf-8", errors="surrogateescape")
        result[path] = state
        if ("R" in state or "C" in state) and index < len(records):
            original = records[index].decode("utf-8", errors="surrogateescape")
            index += 1
            result[original] = state
    return result


def _path_digest(path: Path) -> str:
    try:
        mode = path.lstat().st_mode
        if path.is_symlink():
            value = os.readlink(path).encode("utf-8", errors="surrogateescape")
        elif path.is_file():
            value = path.read_bytes()
        else:
            value = b"<missing>"
    except OSError:
        mode = 0
        value = b"<unreadable>"
    return hashlib.sha256(f"{mode}:".encode("ascii") + value).hexdigest()


def main() -> int:
    """Read a Codex hook event and write its JSON result."""
    try:
        event = json.load(sys.stdin)
        if not isinstance(event, dict):
            raise ValueError("Codex hook input must be a JSON object")
        state_directory = Path(tempfile.gettempdir()) / f"elasticjob-codex-code-handoff-{getattr(os, 'getuid', lambda: 0)()}"
        result = process_event(event, state_directory)
    except (OSError, TypeError, ValueError, json.JSONDecodeError):
        result = {
            "decision": "block",
            "reason": "The code handoff validator failed closed. Inspect the project hook before stopping.",
        }
    json.dump(result, sys.stdout)
    return 0


if __name__ == "__main__":
    sys.exit(main())
