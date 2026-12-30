"""S2-2 管理员开通、双人复核、撤权与不可变审计的真实 API E2E。

前提：
- backend-java 应用以 test profile 指向「独立空测试库 ai_travel_test」启动（默认
  http://localhost:8091/api），V1..V10 已由 Flyway 迁移（含审计触发器）。
- 目标库必须是 test 库；本脚本会直接执行少量 SQL 用于过期/触发器/篡改测试。
- 环境提供 MYSQL_USER / MYSQL_PASSWORD（以及可选 MYSQL_HOST / MYSQL_PORT / MYSQL_EXE）。
- 部署期初始化配置来自 .tools/s22-e2e-secrets.json（本地测试，不提交）：
  primaryUser / secondaryUser / primaryToken / secondaryToken（deadline 等由应用读取）。
  脚本不会打印 token、密码、邀请码全文。

覆盖：V10 初始状态、双人初始化并发/限流/过期拒绝/CLOSED 永久拒绝、双人复核、
撤权三方与人数不足、旧 JWT 立即失效、失败关闭 401、审计哈希独立重算、
外部锚点、断链/记录缺失/尾截断/链头不一致、触发器拒绝 UPDATE/DELETE。
"""
from __future__ import annotations

import concurrent.futures
import json
import os
import pathlib
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid
import hashlib

BASE = os.environ.get("GOV_BASE_URL", "http://localhost:8091/api").rstrip("/")
ROOT = pathlib.Path(__file__).resolve().parents[2]
SECRETS = json.loads((ROOT / ".tools" / "s22-e2e-secrets.json").read_text(encoding="utf-8-sig"))
PRIMARY = SECRETS["primaryUser"]
SECONDARY = SECRETS["secondaryUser"]
PRIMARY_TOKEN = SECRETS["primaryToken"]
SECONDARY_TOKEN = SECRETS["secondaryToken"]
PASSWORD = "GovTest12345"
STAMP = str(int(time.time()))[-6:]
SCHEMA = os.environ.get("S22_TEST_SCHEMA", "ai_travel_test")
if not SCHEMA.endswith("_test"):
    raise SystemExit("refusing to run against non-test schema")
MYSQL_EXE = os.environ.get("MYSQL_EXE", r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe")

RESULTS: list[tuple[str, bool, str]] = []
INVITE_CODES: list[str] = []


def call(method: str, path: str, body=None, token: str | None = None,
         headers: dict | None = None, timeout: int = 60):
    data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(BASE + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    try:
        with opener.open(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", "replace")
            status = resp.status
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "replace")
        status = e.code
    try:
        payload = json.loads(raw) if raw else {}
    except json.JSONDecodeError:
        payload = {"code": -1, "message": raw[:300]}
    return status, payload


def check(name: str, ok: bool, detail="") -> bool:
    RESULTS.append((name, bool(ok), str(detail)))
    print(("PASS " if ok else "FAIL ") + name + ("" if ok else f" -> {str(detail)[:600]}"))
    return bool(ok)


def sql(query: str) -> str:
    env = dict(os.environ)
    if not env.get("MYSQL_PASSWORD"):
        raise RuntimeError("MYSQL_PASSWORD is required for expiry/tamper SQL checks")
    env["MYSQL_PWD"] = env["MYSQL_PASSWORD"]
    p = subprocess.run(
        [MYSQL_EXE, "-h", env.get("MYSQL_HOST", "127.0.0.1"), "-P", env.get("MYSQL_PORT", "3306"),
         "-u", env.get("MYSQL_USER", "ai_travel"), "-D", SCHEMA, "-N", "-B", "-e", query],
        env=env, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if p.returncode != 0:
        raise RuntimeError(f"mysql failed: {p.stderr.strip()[:400]}")
    return p.stdout.strip()


def sql_expect_error(query: str, needle: str) -> bool:
    env = dict(os.environ)
    env["MYSQL_PWD"] = env.get("MYSQL_PASSWORD", "")
    p = subprocess.run(
        [MYSQL_EXE, "-h", env.get("MYSQL_HOST", "127.0.0.1"), "-P", env.get("MYSQL_PORT", "3306"),
         "-u", env.get("MYSQL_USER", "ai_travel"), "-D", SCHEMA, "-N", "-B", "-e", query],
        env=env, capture_output=True, text=True, encoding="utf-8", errors="replace")
    return p.returncode != 0 and needle.lower() in (p.stderr or "").lower()


def register_and_login(username: str) -> str:
    st, body = call("POST", "/auth/register",
                    {"username": username, "password": PASSWORD, "nickname": username})
    if st != 200:
        raise RuntimeError(f"register failed user={username} status={st} body={body}")
    st, body = call("POST", "/auth/login", {"username": username, "password": PASSWORD})
    token = (body.get("data") or {}).get("accessToken")
    if not token:
        raise RuntimeError(f"login failed user={username} status={st} body={body}")
    return token


def login(username: str) -> str | None:
    _, body = call("POST", "/auth/login", {"username": username, "password": PASSWORD})
    return (body.get("data") or {}).get("accessToken")


def role_of(token: str):
    st, body = call("GET", "/auth/me", token=token)
    return st, (body.get("data") or {}).get("role"), body


def require_ok(name: str, st: int, body: dict, predicate):
    data = body.get("data") or {}
    if not check(name, st == 200 and body.get("code") == 0 and predicate(data), body):
        raise SystemExit(2)
    return data


def audit_all(token: str) -> list[dict]:
    st, body = call("GET", "/community/admin/audit?page=1&size=100", token=token)
    if st != 200 or body.get("code") != 0:
        raise RuntimeError(f"audit list failed: {st} {body}")
    return (body.get("data") or {}).get("records") or []


def canonical_independent(rec: dict) -> str:
    obj = {
        "seq": int(rec["seq"]),
        "prev_hash": rec["prevHash"],
        "event_id": rec["eventId"],
        "event_time_utc": rec["eventTimeUtc"],
        "actor_id": None if rec.get("actorId") is None else str(rec["actorId"]),
        "reviewer_id": None if rec.get("reviewerId") is None else str(rec["reviewerId"]),
        "target_user_id": None if rec.get("targetUserId") is None else str(rec["targetUserId"]),
        "action": rec["action"],
        "role": rec.get("role"),
        "result": rec["result"],
        "detail": rec.get("detail"),
        "trace_id": rec.get("traceId"),
    }
    return json.dumps(obj, ensure_ascii=False, separators=(",", ":"))


def independent_chain_check(records: list[dict]) -> tuple[bool, list[str]]:
    errors: list[str] = []
    expected_seq = 1
    expected_prev = "0" * 64
    for r in records:
        seq = int(r["seq"])
        if seq != expected_seq:
            errors.append(f"seq {seq} != {expected_seq}")
        if r["prevHash"] != expected_prev:
            errors.append(f"prev mismatch seq {seq}")
        calc = hashlib.sha256(canonical_independent(r).encode("utf-8")).hexdigest()
        if calc != r["hash"]:
            errors.append(f"hash mismatch seq {seq}")
        expected_prev = calc
        expected_seq = seq + 1
    return len(errors) == 0, errors


def review(actor_token: str, req_id: str, decision: str, reason: str = "E2E"):
    return call("POST", f"/community/admin/role-requests/{req_id}/review",
                {"decision": decision, "reason": reason}, actor_token)


def create_req(actor_token: str, action: str, username: str, role: str | None = None):
    payload = {"action": action, "username": username, "reason": "E2E " + STAMP}
    if role:
        payload["role"] = role
    return call("POST", "/community/admin/role-requests", payload, actor_token)


def accept(token: str, code: str, password: str = PASSWORD):
    return call("POST", "/community/admin/role-requests/accept",
                {"code": code, "password": password}, token)


def main() -> int:
    print(f"管理员治理 E2E base={BASE} schema={SCHEMA}")
    # 0) 独立空库初始状态与账号
    primary_tok = register_and_login(PRIMARY)
    secondary_tok = register_and_login(SECONDARY)
    usernames = {
        "charlie": f"gov_char_{STAMP}", "dave": f"gov_dave_{STAMP}",
        "erin": f"gov_erin_{STAMP}", "frank": f"gov_frank_{STAMP}",
        "grace": f"gov_grace_{STAMP}", "locker": f"gov_lock_{STAMP}",
    }
    tokens = {name: register_and_login(u) for name, u in usernames.items()}
    for name in usernames:
        st, role, _ = role_of(tokens[name])
        check(f"{name} 初始角色为 USER", st == 200 and role == "USER", role)

    st, status = call("GET", "/community/admin/bootstrap-status", token=primary_tok)
    data = status.get("data") or {}
    check("初始 bootstrap 状态为 INITIAL、仅 primary 可用",
          st == 200 and data.get("phase") == "INITIAL" and data.get("primaryAvailable") is True
          and data.get("secondaryAvailable") is False, status)
    status_text = json.dumps(status, ensure_ascii=False)
    check("bootstrap-status 不泄露用户名/凭据/密码",
          all(x not in status_text for x in [PRIMARY, SECONDARY, PRIMARY_TOKEN, SECONDARY_TOKEN, PASSWORD]),
          "sensitive value leaked")

    st, body = call("POST", "/community/admin/bootstrap/secondary",
                    {"password": PASSWORD}, token=secondary_tok,
                    headers={"X-Bootstrap-Token": SECONDARY_TOKEN})
    check("二次初始化在 PRIMARY_DONE 之前被拒绝", st == 403 and body.get("code") != 0, body)

    # 1) Bootstrap 失败限流：同名用户第 5 次失败后锁定；正确 token 在锁定期也拒绝
    last = None
    for i in range(5):
        last = call("POST", "/community/admin/bootstrap/primary", {"password": PASSWORD},
                    token=tokens["locker"], headers={"X-Bootstrap-Token": PRIMARY_TOKEN})
        if i < 4:
            check(f"Bootstrap 失败尝试 {i + 1} 返回 403", last[0] == 403, last[1])
    check("Bootstrap 第 5 次失败触发锁定并返回 429", last is not None and last[0] == 429, last[1])
    locked_again = call("POST", "/community/admin/bootstrap/primary", {"password": PASSWORD},
                        token=tokens["locker"], headers={"X-Bootstrap-Token": PRIMARY_TOKEN})
    check("Bootstrap 锁定期正确凭据也不放行（429）", locked_again[0] == 429, locked_again[1])
    check("Bootstrap 失败响应不含 token/password",
          all(x not in json.dumps(last[1], ensure_ascii=False) for x in [PRIMARY_TOKEN, SECONDARY_TOKEN, PASSWORD]),
          "sensitive value in bootstrap failure")

    # 2) 并发 first primary：只允许一个成功
    barrier = threading.Barrier(4)

    def primary_attempt():
        barrier.wait()
        return call("POST", "/community/admin/bootstrap/primary", {"password": PASSWORD},
                    token=primary_tok, headers={"X-Bootstrap-Token": PRIMARY_TOKEN})

    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as ex:
        results = list(ex.map(lambda _: primary_attempt(), range(4)))
    successes = [r for r in results if r[0] == 200 and r[1].get("code") == 0]
    check("并发 primary 初始化仅一个成功", len(successes) == 1,
          [(s, b.get("code")) for s, b in results])
    check("primary 成功后状态变为 PRIMARY_DONE 且 secondary 可用",
          (successes[0][1].get("data") or {}).get("phase") == "PRIMARY_DONE"
          and (successes[0][1].get("data") or {}).get("secondaryAvailable") is True,
          successes[0][1] if successes else results)
    st, role, _ = role_of(primary_tok)
    check("primary 角色即时生效为 ADMIN（不依赖重新登录/不改 token_version）",
          st == 200 and role == "ADMIN", role)
    st, body = call("POST", "/community/admin/bootstrap/primary", {"password": PASSWORD},
                    token=primary_tok, headers={"X-Bootstrap-Token": PRIMARY_TOKEN})
    check("primary 成功后同入口再次调用被拒绝", st in (403, 409) and body.get("code") != 0, body)

    # 3) secondary：错误凭据被拒、正确三要素成功、随后 CLOSED 永久拒绝
    st, body = call("POST", "/community/admin/bootstrap/secondary", {"password": PASSWORD},
                    token=secondary_tok, headers={"X-Bootstrap-Token": PRIMARY_TOKEN})
    check("SECONDARY 使用 PRIMARY 凭据被拒绝", st == 403, body)
    barrier_sec = threading.Barrier(4)

    def secondary_attempt():
        barrier_sec.wait()
        return call("POST", "/community/admin/bootstrap/secondary", {"password": PASSWORD},
                    token=secondary_tok, headers={"X-Bootstrap-Token": SECONDARY_TOKEN})

    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as ex:
        sec_results = list(ex.map(lambda _: secondary_attempt(), range(4)))
    sec_successes = [r for r in sec_results if r[0] == 200 and r[1].get("code") == 0]
    check("并发 secondary 初始化仅一个成功，其余失败", len(sec_successes) == 1,
          [(s, b.get("code")) for s, b in sec_results])
    sec_data = (sec_successes[0][1].get("data") or {}) if sec_successes else {}
    check("SECONDARY 独立账号+独立凭据+当前密码成功并永久 CLOSED",
          len(sec_successes) == 1 and sec_data.get("phase") == "CLOSED"
          and sec_data.get("primaryAvailable") is False and sec_data.get("secondaryAvailable") is False,
          sec_successes[0][1] if sec_successes else sec_results)
    st, role, _ = role_of(secondary_tok)
    check("secondary 角色即时生效为 ADMIN", st == 200 and role == "ADMIN", role)
    st, body = call("POST", "/community/admin/bootstrap/secondary", {"password": PASSWORD},
                    token=secondary_tok, headers={"X-Bootstrap-Token": SECONDARY_TOKEN})
    check("CLOSED 后 secondary 入口永久拒绝", st in (403, 409), body)
    st, body = call("POST", "/community/admin/bootstrap/primary", {"password": PASSWORD},
                    token=primary_tok, headers={"X-Bootstrap-Token": PRIMARY_TOKEN})
    check("CLOSED 后 primary 入口永久拒绝", st in (403, 409), body)

    # 4) 权限：非 ADMIN 不能进入治理
    dave_tok = tokens["dave"]
    for path, method in [("/community/admin/role-requests?page=1&size=10", "GET"),
                         ("/community/admin/audit?page=1&size=10", "GET"),
                         ("/community/admin/audit/verify", "GET")]:
        st, body = call(method, path, token=dave_tok)
        check(f"USER 访问 {path.split('?')[0]} 被 403 拒绝", st == 403 and body.get("code") == 20003, body)
    st, body = create_req(dave_tok, "GRANT", usernames["dave"], "ADMIN")
    check("USER 发起角色申请被 403 拒绝", st == 403 and body.get("code") == 20003, body)

    # 5) 自邀禁止 + 正常 GRANT 第三管理员（charlie）
    st, body = create_req(primary_tok, "GRANT", PRIMARY, "ADMIN")
    check("管理员不能对自己发起 GRANT", st == 403, body)
    st, body = create_req(primary_tok, "GRANT", usernames["charlie"], "ADMIN")
    cr = require_ok("primary 发起 charlie ADMIN 的 GRANT",
                    st, body, lambda d: d.get("status") == "PENDING_REVIEW"
                    and d.get("role") == "ADMIN" and bool(d.get("inviteCode")))
    charlie_req = str(cr["id"])
    charlie_code = cr["inviteCode"]
    INVITE_CODES.append(charlie_code)
    check("发起 GRANT 响应不含 tokenHash/明文密码",
          "tokenHash" not in json.dumps(body, ensure_ascii=False)
          and PASSWORD not in json.dumps(body, ensure_ascii=False), "unexpected fields")

    st, body = create_req(primary_tok, "GRANT", usernames["charlie"], "ADMIN")
    check("同一目标重复发起被 409/30404 拒绝", st == 409 and body.get("code") == 30404, body)

    st, body = review(primary_tok, charlie_req, "APPROVE")
    check("发起人不能复核自己的申请（403/30406）", st == 403 and body.get("code") == 30406, body)
    st, body = review(tokens["charlie"], charlie_req, "APPROVE")
    check("非管理员不能复核（403）", st == 403, body)
    st, body = review(secondary_tok, charlie_req, "APPROVE", "双人复核通过")
    require_ok("另一管理员复核 GRANT 通过 -> APPROVED", st, body,
               lambda d: d.get("status") == "APPROVED" and d.get("reviewerId") is not None)
    st, body = review(secondary_tok, charlie_req, "APPROVE")
    check("重复复核已处理申请被 409 拒绝", st == 409 and body.get("code") == 30403, body)
    st, body = accept(tokens["charlie"], charlie_code, "WrongPassword123")
    check("接受邀请时错误当前密码被拒", st == 403, body)
    st, body = accept(tokens["charlie"], charlie_code)
    require_ok("目标本人凭邀请码+当前密码接受 -> COMPLETED", st, body,
               lambda d: d.get("status") == "COMPLETED" and d.get("inviteCode") is None)
    st, role, _ = role_of(tokens["charlie"])
    check("charlie 角色即时生效为 ADMIN（授权提升不改 token_version）", st == 200 and role == "ADMIN", role)
    st, body = accept(tokens["charlie"], charlie_code)
    check("邀请码一次性：重复接受被 409 拒绝", st == 409, body)

    # 6) 并发发起同一目标（frank）：只成功一条活跃申请
    barrier2 = threading.Barrier(2)

    def frank_create(actor_tok):
        barrier2.wait()
        return create_req(actor_tok, "GRANT", usernames["frank"], "COMMUNITY_MODERATOR")

    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
        fres = list(ex.map(frank_create, [primary_tok, secondary_tok]))
    fok = [r for r in fres if r[0] == 200 and r[1].get("code") == 0]
    check("并发同一目标邀请只成功一条（另一条 409/30404）",
          len(fok) == 1 and sorted(r[0] for r in fres) == [200, 409], [(s, b.get("code")) for s, b in fres])
    frank_req = str((fok[0][1].get("data") or {})["id"]) if fok else ""
    if fok:
        INVITE_CODES.append((fok[0][1].get("data") or {}).get("inviteCode") or "")
    sql(f"UPDATE t_admin_role_change SET expires_at = DATE_SUB(NOW(), INTERVAL 1 MINUTE) WHERE id = {int(frank_req)}")
    st, body = review(secondary_tok, frank_req, "APPROVE")
    check("已过期申请复核被 409 拒绝", st == 409 and body.get("code") == 30403, body)

    # 7) 并发复核 + 审核员邀请/撤权（三名 ADMIN 已就绪）
    st, body = create_req(primary_tok, "GRANT", usernames["erin"], "COMMUNITY_MODERATOR")
    erin_req_obj = require_ok("primary 发起 erin COMMUNITY_MODERATOR 的 GRANT", st, body,
                              lambda d: d.get("status") == "PENDING_REVIEW"
                              and d.get("inviteCode"))
    erin_req = str(erin_req_obj["id"])
    erin_code = erin_req_obj["inviteCode"]
    INVITE_CODES.append(erin_code)
    st, body = review(secondary_tok, erin_req, "REJECT", "测试驳回")
    require_ok("复核 REJECT -> REJECTED，释放 active_key", st, body,
               lambda d: d.get("status") == "REJECTED" and d.get("reviewReason") == "测试驳回")
    # 新申请用于并发复核（原 REJECTED 不占用 active_key）
    st, body = create_req(primary_tok, "GRANT", usernames["erin"], "COMMUNITY_MODERATOR")
    erin_req_obj = require_ok("驳回后可为同一目标重新发起", st, body,
                              lambda d: d.get("status") == "PENDING_REVIEW" and d.get("inviteCode"))
    erin_req = str(erin_req_obj["id"])
    erin_code = erin_req_obj["inviteCode"]
    INVITE_CODES.append(erin_code)
    barrier3 = threading.Barrier(2)

    def review_erin(actor_tok):
        barrier3.wait()
        return review(actor_tok, erin_req, "APPROVE", "并发复核")

    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
        rres = list(ex.map(review_erin, [secondary_tok, tokens["charlie"]]))
    check("并发复核同一申请仅一个成功，另一个 409/30403",
          sum(1 for s, b in rres if s == 200 and b.get("code") == 0) == 1
          and sorted(s for s, _ in rres) == [200, 409], [(s, b.get("code")) for s, b in rres])
    st, body = accept(tokens["erin"], erin_code, "WrongPassword123")
    check("审核员邀请接受时错误密码被拒", st == 403, body)
    st, body = accept(tokens["charlie"], erin_code)
    check("非目标用户不能接受他人邀请", st in (403, 404), body)
    st, body = accept(tokens["erin"], erin_code)
    require_ok("erin 接受审核员邀请 -> COMPLETED", st, body,
               lambda d: d.get("status") == "COMPLETED")
    st, role, _ = role_of(tokens["erin"])
    check("erin 角色为 COMMUNITY_MODERATOR", st == 200 and role == "COMMUNITY_MODERATOR", role)
    st, body = call("GET", "/community/admin/role-requests?page=1&size=5", token=tokens["erin"])
    check("审核员仍不能访问仅 ADMIN 的治理列表（403）", st == 403, body)

    # 8) 并发撤权（REVOKE erin，两名复核人），以及重复撤权/旧 JWT 立即失效
    st, body = create_req(primary_tok, "REVOKE", usernames["erin"])
    revoke_erin_obj = require_ok("primary 发起撤销 erin 审核员申请", st, body,
                                 lambda d: d.get("action") == "REVOKE"
                                 and d.get("status") == "PENDING_REVIEW" and d.get("inviteCode") is None)
    revoke_erin = str(revoke_erin_obj["id"])
    barrier4 = threading.Barrier(2)

    def revoke_review(actor_tok):
        barrier4.wait()
        return review(actor_tok, revoke_erin, "APPROVE", "并发撤权")

    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
        rvres = list(ex.map(revoke_review, [secondary_tok, tokens["charlie"]]))
    check("并发撤权同一申请仅一个成功，另一个 409/30403",
          sum(1 for s, b in rvres if s == 200 and b.get("code") == 0) == 1
          and sorted(s for s, _ in rvres) == [200, 409], [(s, b.get("code")) for s, b in rvres])
    st, body = call("GET", "/auth/me", token=tokens["erin"])
    check("撤权后 erin 旧 JWT 下一请求立即 401/20002", st == 401 and body.get("code") == 20002, body)
    st, body = review(secondary_tok, revoke_erin, "APPROVE")
    check("重复复核已撤权申请被 409 拒绝", st == 409 and body.get("code") == 30403, body)
    new_erin = login(usernames["erin"])
    st, role, _ = role_of(new_erin or "")
    check("erin 重新登录后角色为 USER", st == 200 and role == "USER", role)
    tokens["erin"] = new_erin

    # 9) 目标管理员不能复核自己的撤权；三方撤权成功（charlie ADMIN）
    st, body = create_req(primary_tok, "REVOKE", usernames["charlie"])
    revoke_charlie_obj = require_ok("primary 发起撤销 charlie ADMIN 申请（3 名 ADMIN）",
                                    st, body, lambda d: d.get("status") == "PENDING_REVIEW"
                                    and d.get("role") == "ADMIN")
    revoke_charlie = str(revoke_charlie_obj["id"])
    st, body = review(tokens["charlie"], revoke_charlie, "APPROVE")
    check("目标管理员不能复核涉及自己的撤权（403/30406）", st == 403 and body.get("code") == 30406, body)
    st, body = review(secondary_tok, revoke_charlie, "APPROVE", "三方分离撤权")
    require_ok("另一管理员复核通过，charlie 立即撤权 -> COMPLETED", st, body,
               lambda d: d.get("status") == "COMPLETED")
    st, body = call("GET", "/auth/me", token=tokens["charlie"])
    check("撤权后 charlie 旧 JWT 立即 401/20002", st == 401 and body.get("code") == 20002, body)
    new_charlie = login(usernames["charlie"])
    st, role, _ = role_of(new_charlie or "")
    check("charlie 重新登录后角色为 USER", st == 200 and role == "USER", role)
    tokens["charlie"] = new_charlie

    # 10) 只有 2 名 ADMIN 时撤销 ADMIN 必须拒绝，无绕过
    st, body = create_req(primary_tok, "REVOKE", usernames["dave"], "ADMIN")
    check("对非管理员目标 REVOKE 被拒（409）", st == 409, body)
    st, body = create_req(primary_tok, "REVOKE", SECONDARY)
    check("仅 2 名 ADMIN 撤销 ADMIN 返回 409/30401（无可绕过）",
          st == 409 and body.get("code") == 30401, body)
    # 管理员不能撤销自己（自撤）
    st, body = create_req(primary_tok, "REVOKE", PRIMARY)
    check("管理员不能对自己发起 REVOKE", st == 403, body)
    # 非管理员目标发起撤销仍被拒绝
    st, body = create_req(primary_tok, "REVOKE", usernames["dave"])
    check("目标当前无管理角色时 REVOKE 被 409 拒绝", st == 409, body)

    # 11) APPROVED 但已过期的邀请接受被拒
    st, body = create_req(primary_tok, "GRANT", usernames["grace"], "COMMUNITY_MODERATOR")
    grace_obj = require_ok("发起 grace 邀请（用于批准后过期测试）", st, body,
                           lambda d: bool(d.get("inviteCode")))
    grace_req, grace_code = str(grace_obj["id"]), grace_obj["inviteCode"]
    INVITE_CODES.append(grace_code)
    st, body = review(secondary_tok, grace_req, "APPROVE")
    require_ok("grace 邀请复核通过", st, body, lambda d: d.get("status") == "APPROVED")
    sql(f"UPDATE t_admin_role_change SET expires_at = DATE_SUB(NOW(), INTERVAL 1 MINUTE) WHERE id = {int(grace_req)}")
    st, body = accept(tokens["grace"], grace_code)
    check("已过期的 APPROVED 邀请接受被拒（409/30403）",
          st == 409 and body.get("code") == 30403, body)

    # 12) 审计：仅 ADMIN、独立重算哈希链、锚点检查；不泄露凭据
    st, body = call("GET", "/community/admin/audit?page=1&size=5", token=tokens["dave"])
    check("普通用户不能查看审计", st == 403, body)
    records = audit_all(primary_tok)
    check("审计事件已记录初始化/申请/复核/撤权等",
          all(any(r.get("action") == a for r in records) for a in
              ["BOOTSTRAP_PRIMARY", "BOOTSTRAP_SECONDARY", "BOOTSTRAP_CLOSED",
               "BOOTSTRAP_LOCKOUT", "ROLE_CHANGE_CREATE", "ROLE_CHANGE_REVIEW",
               "ROLE_CHANGE_ACCEPT", "ROLE_CHANGE_REVOKE"]),
          sorted({r.get("action") for r in records}))
    check("审计记录含 seq/event_id/prev_hash/hash 链式字段",
          all(all(k in r and r[k] not in (None, "") for k in ("seq", "eventId", "prevHash", "hash"))
              for r in records), "missing chain fields")
    independent_ok, independent_errors = independent_chain_check(records)
    check("Python 独立按规范化 JSON 重算全链哈希与 prev_hash 通过",
          independent_ok, independent_errors[:3])
    audit_text = json.dumps(records, ensure_ascii=False)
    check("审计列表不含密码/JWT/初始化凭据/邀请码明文",
          all(x not in audit_text for x in [PASSWORD, PRIMARY_TOKEN, SECONDARY_TOKEN,
                                            primary_tok, secondary_tok] + INVITE_CODES),
          "sensitive value in audit")

    st, body = call("GET", "/community/admin/audit/verify", token=primary_tok)
    verify_data = require_ok("ADMIN 全链 verify 通过", st, body,
                             lambda d: d.get("ok") is True and not d.get("failures"))
    head_hash = verify_data.get("computedHeadHash")
    check("verify 返回 count/lastSeq/computedHeadHash/recordedHead",
          verify_data.get("count") == len(records)
          and int(verify_data.get("lastSeq")) == len(records)
          and (verify_data.get("recordedHead") or {}).get("lastHash") == head_hash,
          verify_data)
    st, body = call("GET", f"/community/admin/audit/verify?expectedHeadHash={head_hash}", token=primary_tok)
    require_ok("verify 使用正确外部锚点通过", st, body, lambda d: d.get("ok") is True)
    st, body = call("GET", "/community/admin/audit/verify?expectedHeadHash=" + "f" * 64, token=primary_tok)
    vd = body.get("data") or {}
    check("verify 外部锚点不一致被发现（EXTERNAL_ANCHOR_MISMATCH）",
          st == 200 and vd.get("ok") is False
          and any(f.get("type") == "EXTERNAL_ANCHOR_MISMATCH" for f in vd.get("failures") or []), body)

    # 13) 触发器拒绝 UPDATE/DELETE；随后临时移除触发器模拟高权限篡改，verify 必须发现
    target_seq = int(records[len(records) // 2]["seq"])
    check("数据库触发器拒绝 UPDATE 审计行",
          sql_expect_error(f"UPDATE t_admin_audit_log SET detail='tampered' WHERE seq={target_seq}",
                           "append-only"), "trigger did not block UPDATE")
    last_seq = int(records[-1]["seq"])
    check("数据库触发器拒绝 DELETE 审计行",
          sql_expect_error(f"DELETE FROM t_admin_audit_log WHERE seq={last_seq}",
                           "append-only"), "trigger did not block DELETE")
    st, body = call("GET", "/community/admin/audit/verify", token=primary_tok)
    require_ok("触发器拦截后链仍完整", st, body, lambda d: d.get("ok") is True)

    sql("DROP TRIGGER trg_admin_audit_no_update; DROP TRIGGER trg_admin_audit_no_delete;")
    sql(f"UPDATE t_admin_audit_log SET detail = CONCAT(COALESCE(detail,''), 'TAMPER') WHERE seq = {target_seq};")
    sql(f"DELETE FROM t_admin_audit_log WHERE seq = {last_seq};")
    sql("UPDATE t_admin_audit_head SET last_hash = REPEAT('a', 64) WHERE id = 1;")
    st, body = call("GET", "/community/admin/audit/verify", token=primary_tok)
    vd = body.get("data") or {}
    types = {f.get("type") for f in vd.get("failures") or []}
    check("verify 发现内容篡改（HASH_MISMATCH/CHAIN_BROKEN）",
          vd.get("ok") is False and ("HASH_MISMATCH" in types or "CHAIN_BROKEN" in types),
          sorted(types))
    check("verify 发现尾截断/记录缺失（TAIL_TRUNCATED 或 MISSING_RECORD）",
          "TAIL_TRUNCATED" in types or "MISSING_RECORD" in types, sorted(types))
    check("verify 发现链头不一致（HEAD_HASH_MISMATCH / HEAD_MISMATCH）",
          "HEAD_HASH_MISMATCH" in types or "HEAD_MISMATCH" in types, sorted(types))

    total = len(RESULTS)
    passed = sum(1 for _, ok, _ in RESULTS if ok)
    print(f"\n共 {total} 项检查：PASS {passed} / FAIL {total - passed}")
    return 0 if passed == total else 1


if __name__ == "__main__":
    try:
        sys.exit(main())
    except SystemExit:
        raise
    except Exception as exc:  # noqa: BLE001
        print(f"E2E_ABORT {type(exc).__name__}: {exc}")
        sys.exit(2)
