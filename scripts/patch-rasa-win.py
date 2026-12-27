#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""修 Rasa 3.6 在 Windows 上加载模型失败（WinError 123）的问题。

现象
----
`rasa run --model models/xxx.tar.gz` 能起服务、端口能听，但日志里是：

    WARNING  No valid model found at models\\xxx.tar.gz!
    INFO     Rasa server is up and running.
    ERROR    No agent loaded.

之后所有 `POST /model/parse` 一律返回 409 Conflict。

根因
----
`rasa/engine/storage/local_model_storage.py` 的 `_extract_archive_to_directory`
在 win32 分支里做了：

    tar.extractall(f"\\\\?\\{temporary_directory}")

`\\\\?\\` 是 Windows 长路径前缀，它要求路径里全部用反斜杠；而 tar 包里的成员名
是 `components/train_TEDPolicy2/...` 这种正斜杠形式，拼起来就变成
`\\\\?\\C:\\...\\tmpXXXX\\components/train_TEDPolicy2`，Windows 直接报
`[WinError 123] 文件名、目录名或卷标语法不正确`，解压中断 → 模型目录不完整。

修法
----
去掉长路径前缀，走普通 `tar.extractall(temporary_directory)`。Rasa 解压用的是
系统临时目录（`%TEMP%\\tmpXXXX`），路径很短，本来就碰不到 260 字符限制。

用法
----
在 `ai-assistant/rasa-zh-exam-bot` 目录下执行（哪个 python 都行，要用装了 rasa 的那个 venv）：

    .\\.venv\\Scripts\\python.exe ..\\..\\scripts\\patch-rasa-win.py

可重复执行（幂等）；重装 venv 后需要再跑一次。
"""
import io
import sys
from pathlib import Path

OLD = 'tar.extractall(f"\\\\\\\\?\\\\{temporary_directory}")'
OLD_ALT = 'tar.extractall(f"\\\\?\\\\{temporary_directory}")'
NEW = "tar.extractall(temporary_directory)"

HERE = Path(__file__).resolve().parent

CANDIDATES = [
    HERE.parent / "ai-assistant" / "rasa-zh-exam-bot" / ".venv" / "Lib" / "site-packages"
    / "rasa" / "engine" / "storage" / "local_model_storage.py",
    HERE.parent / "ai-assistant" / "rasa-zh-exam-bot" / ".venv" / "lib" / "site-packages"
    / "rasa" / "engine" / "storage" / "local_model_storage.py",
]


def main() -> int:
    target = None
    for p in CANDIDATES:
        if p.is_file():
            target = p
            break
    if target is None:
        root = Path.cwd() / ".venv"
        for pat in ("Lib/site-packages", "lib/site-packages"):
            p = root / pat / "rasa" / "engine" / "storage" / "local_model_storage.py"
            if p.is_file():
                target = p
                break
    if target is None:
        print("[FAIL] 没找到 rasa 的 local_model_storage.py，请确认 venv 路径")
        return 2

    text = target.read_text(encoding="utf-8")
    if OLD not in text and OLD_ALT not in text:
        if "tar.extractall(temporary_directory)" in text or "PATCH(hms)" in text:
            print("[OK] 已是修好的版本，无需改动：%s" % target)
            return 0
        print("[WARN] 没找到预期的 extractall 调用，可能 Rasa 版本不同，请人工确认：%s" % target)
        return 1

    patched = text.replace(OLD, NEW).replace(OLD_ALT, NEW)
    patched = patched.replace(
        "            if sys.platform == \"win32\":",
        "            if sys.platform == \"win32\":\n"
        "                # PATCH(hms): 原用 \\\\?\\ 长路径前缀，与 tar 成员名的正斜杠冲突，\n"
        "                # Windows 抛 WinError 123 导致模型解压失败；临时目录路径很短，无需前缀。\n",
        1,
    )
    target.write_text(patched, encoding="utf-8")
    print("[OK] 已修补：%s" % target)
    print("     下一步重启 rasa run 即可正常加载模型。")
    return 0


if __name__ == "__main__":
    if hasattr(sys.stdout, "reconfigure"):
        try:
            sys.stdout.reconfigure(encoding="utf-8")
        except Exception:
            pass
    sys.exit(main())
