import json
import os
import re
import sys


BLOCKED_DESTRUCTIVE_KEYWORDS = [
    "drop database",
    "rm -rf /",
    "format c:",
    ":(){ :|:& };:",
]

BLOCKED_DESTRUCTIVE_PATTERNS = [
    # 拦截任意位置带 --force / -f / --force-with-lease 的 git push（如 git push origin v1.0.9 --force）
    r"\bgit\s+push\b[^\n;&|]*\s(--force|-f|--force-with-lease)(\s|$|;|&&|\|)",
]

PRIVATE_PATH_PATTERNS = [
    r"(^|[\s\"'])(?:\.[\\/])?scripts([\\/]|$)",
    r"(^|[\s\"'\\/.])[^\s\"'\\/]+\.(bat|ps1)\b",
    r"(^|[\s\"'\\/.])build\.config(\.[^.\s]+)?\.json\b",
    r"(^|[\s\"'\\/.])\.env(\.|$|\s|\"|')",
]


def evaluate_command(cmd_raw: str, env: dict | None = None) -> tuple[str, str | None]:
    """Evaluate a shell command against LedgerPro execution guardrails.

    Returns ("allow", None) or ("deny", reason).
    """
    env = env if env is not None else os.environ
    cmd = (cmd_raw or "").strip()
    cmd_lower = cmd.lower()

    if not cmd_lower:
        return "allow", None

    # 1. Destructive commands (never allowed)
    for keyword in BLOCKED_DESTRUCTIVE_KEYWORDS:
        if keyword in cmd_lower:
            return "deny", f"安全拦截：检测到高危指令 '{keyword}'，已禁止执行！"
    for pat in BLOCKED_DESTRUCTIVE_PATTERNS:
        if re.search(pat, cmd_lower):
            return "deny", "安全拦截：检测到强制推送或高危指令，已禁止执行！"

    # 2. Private devops/release files must never be staged into git
    if re.search(r"\bgit\s+add\b", cmd_lower):
        for pat in PRIVATE_PATH_PATTERNS:
            if re.search(pat, cmd_lower):
                return (
                    "deny",
                    "安全拦截：私有发包/运维脚本与环境变量文件受不开源红线保护，禁止 git add！",
                )

    # 3. Git remote/tag write operations require explicit user authorization
    if env.get("LEDGER_ALLOW_GIT_WRITE") != "1":
        if re.search(r"\bgit\s+(push|tag)\b", cmd_lower):
            return (
                "deny",
                "红线拦截：严禁擅自执行 git push / git tag。请先向用户汇报改动，获明确授权后再执行。",
            )

    return "allow", None


def main():
    try:
        input_data = sys.stdin.read()
        if not input_data.strip():
            print(json.dumps({"decision": "allow"}))
            return
        payload = json.loads(input_data)
        tool_call = payload.get("toolCall", {})
        args = tool_call.get("args", {})
        cmd = args.get("CommandLine", "")

        decision, reason = evaluate_command(cmd)
        if decision == "deny":
            print(json.dumps({"decision": "deny", "reason": reason}, ensure_ascii=False))
        else:
            print(json.dumps({"decision": "allow"}))
    except Exception:
        print(json.dumps({"decision": "allow"}))


if __name__ == "__main__":
    main()
