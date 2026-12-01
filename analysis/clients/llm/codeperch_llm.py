"""供 LLM CLI 使用的单问题工具箱。项目、请求和租约由宿主保管。"""
import asyncio
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re

import httpx
import llm
from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client


PREFIX = "codeperch_analysis_"
TOOLS = {PREFIX + name for name in ("capabilities", "read", "claim", "apply")}
IDENTIFIER = re.compile(r"[A-Za-z0-9_-]{1,96}")


class CodePerch(llm.Toolbox):
    def __init__(self, port: int, project: str, analysis: str, question: str, request: str):
        if type(port) is not int or not 1 <= port <= 65535 or not Path(project).is_absolute():
            raise ValueError("Invalid local IDE endpoint or project")
        if not all(IDENTIFIER.fullmatch(value) for value in (analysis, question, request)):
            raise ValueError("Invalid review target")
        self._endpoint = f"http://127.0.0.1:{port}/stream"
        self._project = project
        self._analysis = analysis
        self._question = question
        self._request = request
        self._lease = None

    async def _exchange(self, operation, fields):
        headers = {"IJ_MCP_ALLOWED_TOOLS": ",".join(sorted(TOOLS))}
        async with asyncio.timeout(12), httpx.AsyncClient(headers=headers, trust_env=False, follow_redirects=False) as http:
            async with streamable_http_client(self._endpoint, http_client=http) as (reader, writer, _):
                async with ClientSession(reader, writer) as session:
                    await session.initialize()
                    listed = await session.list_tools()
                    if {tool.name for tool in listed.tools} != TOOLS or listed.nextCursor:
                        return {"error": "UNSUPPORTED"}
                    capabilities = await session.call_tool(PREFIX + "capabilities", {"projectPath": self._project})
                    available = self._object(capabilities)
                    if available.get("protocolVersion") != "1.0" or not TOOLS.issubset(available.get("operations", [])):
                        return {"error": "UNSUPPORTED"}
                    args = {"projectPath": self._project, "analysisId": self._analysis, **fields}
                    return self._object(await session.call_tool(PREFIX + operation, args))

    @staticmethod
    def _object(response):
        if response.isError or len(response.content) != 1 or response.content[0].type != "text":
            raise ValueError("Invalid native response")
        raw = response.content[0].text
        if len(raw.encode("utf-8")) > 100_000:
            raise ValueError("Oversized native response")
        value = json.loads(raw)
        if isinstance(value, str):
            value = json.loads(value)
        if not isinstance(value, dict):
            raise ValueError("Invalid native response")
        return value

    def _call(self, operation, fields):
        try:
            result = asyncio.run(self._exchange(operation, fields))
            if "error" in result:
                code = result["error"]
                return {"error": code if isinstance(code, str) and re.fullmatch(r"[A-Z_]{1,48}", code) else "INVALID_RESPONSE"}
            return result
        except Exception:
            # 传输异常可能含原始请求。对模型仅返回固定原因。
            return {"error": "MCP_UNAVAILABLE"}

    def read(self) -> dict:
        """Read the approved question, source range and redacted evidence for this review."""
        result = self._call("read", {"questionId": self._question})
        if "error" in result:
            return result
        fields = ("revision", "question", "anchors", "evidence", "findings", "truncated")
        if (result.get("analysisId") != self._analysis or not isinstance(result.get("question"), dict)
                or result["question"].get("id") != self._question or not all(key in result for key in fields)):
            return {"error": "INVALID_RESPONSE"}
        return {key: result[key] for key in fields}

    def claim(self) -> dict:
        """Claim the bound request after the IDE user has authorized one reply."""
        if not self._lease or datetime.now(timezone.utc) >= self._lease[2]:
            result = self._call("claim", {"requestId": self._request, "clientId": "llm-codeperch"})
            if "error" in result:
                return {"error": result["error"]}
            try:
                token, revision = result["leaseToken"], result["baseRevision"]
                expiry = datetime.fromisoformat(result["expiresAt"])
                if not IDENTIFIER.fullmatch(token) or type(revision) is not int or revision < 1 or expiry.tzinfo is None:
                    raise ValueError()
                self._lease = (token, revision, expiry)
            except (KeyError, TypeError, ValueError):
                return {"error": "INVALID_RESPONSE"}
        return {"claimed": True, "baseRevision": self._lease[1], "expiresAt": self._lease[2].isoformat()}

    def apply(self, evidenceId: str, text: str) -> dict:
        """Save one short interpretation citing an evidence ID returned by read. Call claim first."""
        if self._lease is None:
            return {"error": "CLAIM_REQUIRED"}
        if (not isinstance(evidenceId, str) or not IDENTIFIER.fullmatch(evidenceId)
                or not isinstance(text, str) or not text.strip() or len(text) > 1000):
            return {"error": "INVALID_REQUEST"}
        payload = json.dumps([evidenceId, text], ensure_ascii=False).encode("utf-8")
        result = self._call("apply", {"requestId": self._request, "leaseToken": self._lease[0],
            "baseRevision": self._lease[1], "proposalId": hashlib.sha256(payload).hexdigest(),
            "kind": "finding", "evidenceId": evidenceId, "text": text})
        if "error" in result:
            return {"error": result["error"]}
        if not all(key in result for key in ("receiptId", "resultId", "revision")):
            return {"error": "INVALID_RESPONSE"}
        return {key: result[key] for key in ("receiptId", "resultId", "revision")}


@llm.hookimpl
def register_tools(register):
    register(CodePerch)
