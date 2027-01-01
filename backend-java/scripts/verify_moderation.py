"""S2-3 社区举报、申诉与审核记录的真实 API E2E。

前提：
- backend-java 以 test profile 指向独立空测试库 ai_travel_test 启动（默认 http://localhost:8091/api）；
  Flyway 已应用 V1..V11（含 t_moderation_audit_log 触发器）。
- 环境提供 MYSQL_USER / MYSQL_PASSWORD（及可选 MYSQL_HOST / MYSQL_PORT / MYSQL_EXE）。
- 部署期 bootstrap 配置来自 .tools/s22-e2e-secrets.json（本地测试，不提交）；
  若库内尚未初始化管理员，脚本用 primary/secondary 完成双人初始化；若已初始化则直接登录已存在管理员。
- 脚本只允许指向 *_test 库；会直接执行少量 SQL 用于申诉期限过期与触发器验证。
- 不打印密码、bootstrap token、JWT、邀请码。

覆盖：角色矩阵、非公开/非法目标不可举报、重复举报与并发、风险排序、不受理、删评论/下架文章、
同目标其余举报自动关闭、处置记录与申诉资格、7 天时限、一次申诉、原处置人/内容作者回避、
维持/撤销恢复、申诉期间保持不可见、直接下架/评论删除的申诉、审核记录与只追加触发器、身份不泄露。
"""
from __future__ import annotations

import concurrent.futures
import json
import os
import pathlib
import subprocess
import threading
import time
import urllib.error
import urllib.request

BASE = os.environ.get("MOD_BASE_URL", "http://localhost:8091/api").rstrip("/")
ROOT = pathlib.Path(__file__).resolve().parents[2]
SECRETS = json.loads((ROOT / ".tools" / "s22-e2e-secrets.json").read_text(encoding="utf-8-sig"))
PRIMARY = SECRETS["primaryUser"]
SECONDARY = SECRETS["secondaryUser"]
PRIMARY_TOKEN = SECRETS["primaryToken"]
SECONDARY_TOKEN = SECRETS["secondaryToken"]
PASSWORD = "GovTest12345"
STAMP = str(int(time.time()))[-8:]
SCHEMA = os.environ.get("MOD_TEST_SCHEMA", "ai_travel_test")
if not SCHEMA.endswith("_test"):
    raise SystemExit("refusing to run against non-test schema")
MYSQL_EXE = os.environ.get("MYSQL_EXE", r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe")

RESULTS: list[tuple[str, bool, str]] = []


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
    except Exception as e:  # noqa: BLE001
        return -1, {"code": -1, "message": str(e)}
    try:
        payload = json.loads(raw) if raw else {}
    except json.JSONDecodeError:
        payload = {"code": -1, "message": raw[:300]}
    return status, payload


def check(name: str, ok: bool, detail="") -> bool:
    RESULTS.append((name, bool(ok), str(detail)))
    print(("PASS " if ok else "FAIL ") + name + ("" if ok else f" -> {str(detail)[:700]}"))
    return bool(ok)


def must(name: str, st: int, body: dict, predicate=lambda d: True):
    data = body.get("data") or {}
    if not (st == 200 and body.get("code") == 0 and predicate(data)):
        check(name, False, f"http={st} body={json.dumps(body, ensure_ascii=False)[:600]}")
        raise SystemExit(2)
    return data


def sql(query: str) -> str:
    env = dict(os.environ)
    if not env.get("MYSQL_PASSWORD"):
        raise RuntimeError("MYSQL_PASSWORD is required for SQL checks")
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


def ensure_user_login(username: str) -> str:
    st, body = call("POST", "/auth/login", {"username": username, "password": PASSWORD})
    if st == 200 and body.get("code") == 0:
        return (body.get("data") or {}).get("accessToken")
    st, body = call("POST", "/auth/register",
                    {"username": username, "password": PASSWORD, "nickname": username})
    if not (st == 200 and body.get("code") == 0):
        raise SystemExit(f"register failed user={username} http={st} body={str(body)[:300]}")
    st, body = call("POST", "/auth/login", {"username": username, "password": PASSWORD})
    token = (body.get("data") or {}).get("accessToken")
    if not token:
        raise SystemExit(f"login failed user={username} http={st} body={str(body)[:300]}")
    return token


def me(token: str) -> dict:
    _, body = call("GET", "/auth/me", token=token)
    return body.get("data") or {}


def role_of(token: str) -> str:
    return me(token).get("role")


def setup_admins() -> tuple[str, str]:
    primary_tok = ensure_user_login(PRIMARY)
    secondary_tok = ensure_user_login(SECONDARY)
    if role_of(primary_tok) != "ADMIN":
        st, status = call("GET", "/community/admin/bootstrap-status", token=primary_tok)
        phase = (status.get("data") or {}).get("phase")
        if phase == "CLOSED":
            raise SystemExit(f"primary {PRIMARY} is not ADMIN but bootstrap is CLOSED; clean test DB")
        if (status.get("data") or {}).get("primaryAvailable") is not True:
            raise SystemExit(f"bootstrap primary unavailable: {status}")
        st, body = call("POST", "/community/admin/bootstrap/primary", {"password": PASSWORD},
                        token=primary_tok, headers={"X-Bootstrap-Token": PRIMARY_TOKEN})
        must("primary 双人初始化", st, body, lambda d: d.get("phase") == "PRIMARY_DONE")
    if role_of(secondary_tok) != "ADMIN":
        st, status = call("GET", "/community/admin/bootstrap-status", token=secondary_tok)
        if (status.get("data") or {}).get("secondaryAvailable") is not True:
            raise SystemExit(f"bootstrap secondary unavailable: {status}")
        st, body = call("POST", "/community/admin/bootstrap/secondary", {"password": PASSWORD},
                        token=secondary_tok, headers={"X-Bootstrap-Token": SECONDARY_TOKEN})
        must("secondary 双人初始化关闭", st, body, lambda d: d.get("phase") == "CLOSED")
    check("primary 为 ADMIN", role_of(primary_tok) == "ADMIN", role_of(primary_tok))
    check("secondary 为 ADMIN", role_of(secondary_tok) == "ADMIN", role_of(secondary_tok))
    return primary_tok, secondary_tok


def grant_moderator(username: str, primary_tok: str, secondary_tok: str) -> str:
    tok = ensure_user_login(username)
    st, body = call("POST", "/community/admin/role-requests",
                    {"action": "GRANT", "username": username, "role": "COMMUNITY_MODERATOR",
                     "reason": "S2-3 E2E"}, primary_tok)
    data = must(f"创建审核员邀请 {username}", st, body,
                lambda d: d.get("status") == "PENDING_REVIEW" and bool(d.get("inviteCode")))
    req_id, code = str(data["id"]), data["inviteCode"]
    st, body = call("POST", f"/community/admin/role-requests/{req_id}/review",
                    {"decision": "APPROVE", "reason": "E2E 复核"}, secondary_tok)
    must(f"复核审核员邀请 {username}", st, body, lambda d: d.get("status") == "APPROVED")
    st, body = call("POST", "/community/admin/role-requests/accept",
                    {"code": code, "password": PASSWORD}, tok)
    must(f"接受审核员邀请 {username}", st, body, lambda d: d.get("status") == "COMPLETED")
    return ensure_user_login(username)


def create_article(token: str, title: str, content: str) -> str:
    st, body = call("POST", "/community/articles", {"title": title, "summary": "E2E 摘要",
                    "content": content, "category": "其他", "destination": "成都",
                    "days": 1, "tags": "E2E"}, token)
    data = must(f"创建文章 {title}", st, body, lambda d: d.get("status") == "DRAFT")
    return str(data["id"])


def submit_article(token: str, article_id: str):
    st, body = call("POST", f"/community/articles/{article_id}/submit", token=token)
    must(f"提交文章 {article_id}", st, body, lambda d: d.get("status") == "PENDING")


def approve_article(token: str, article_id: str):
    st, body = call("POST", f"/community/admin/articles/{article_id}/approve", token=token)
    must(f"通过文章 {article_id}", st, body)


def publish_article(author_token: str, approver_token: str, title: str, content: str) -> str:
    article_id = create_article(author_token, title, content)
    submit_article(author_token, article_id)
    approve_article(approver_token, article_id)
    return article_id


def add_comment(token: str, article_id: str, content: str) -> str:
    st, body = call("POST", f"/community/articles/{article_id}/comments", {"content": content}, token)
    data = must(f"新增评论 {content[:12]}", st, body)
    return str(data["id"])


def create_report(token: str, target_type: str, target_id: str, reason: str, detail: str = ""):
    return call("POST", "/community/reports",
                {"targetType": target_type, "targetId": target_id, "reasonCode": reason,
                 "detail": detail}, token)


def report_ok(name: str, token: str, target_type: str, target_id: str, reason: str, detail: str = "") -> dict:
    st, body = create_report(token, target_type, target_id, reason, detail)
    return must(name, st, body, lambda d: bool(d.get("id")))


def my_reports(token: str, status: str | None = None) -> list[dict]:
    params = "?page=1&size=50" + (f"&status={status}" if status else "")
    st, body = call("GET", "/community/me/reports" + params, token=token)
    if st != 200 or body.get("code") != 0:
        return []
    return (body.get("data") or {}).get("records") or []


def find(records: list[dict], rid) -> dict | None:
    for r in records:
        if str(r.get("id")) == str(rid):
            return r
    return None


def admin_reports(token: str, status: str = "PENDING", target_type: str | None = None):
    path = f"/community/admin/reports?page=1&size=50&status={status}"
    if target_type:
        path += f"&targetType={target_type}"
    return call("GET", path, token=token)


def admin_appeals(token: str, status: str = "PENDING_REVIEW"):
    return call("GET", f"/community/admin/appeals?page=1&size=50&status={status}", token=token)


def main() -> int:
    print(f"S2-3 举报/申诉 E2E base={BASE} schema={SCHEMA} stamp={STAMP}")
    primary_tok, secondary_tok = setup_admins()
    mod1_name, mod2_name = f"mod1_{STAMP}", f"mod2_{STAMP}"
    mod1_tok = grant_moderator(mod1_name, primary_tok, secondary_tok)
    mod2_tok = grant_moderator(mod2_name, primary_tok, secondary_tok)
    check("mod1 为 COMMUNITY_MODERATOR", role_of(mod1_tok) == "COMMUNITY_MODERATOR", role_of(mod1_tok))
    check("mod2 为 COMMUNITY_MODERATOR", role_of(mod2_tok) == "COMMUNITY_MODERATOR", role_of(mod2_tok))

    author_name, commenter_name = f"author_{STAMP}", f"commenter_{STAMP}"
    reporter1_name, reporter2_name = f"rep1_{STAMP}", f"rep2_{STAMP}"
    author_tok = ensure_user_login(author_name)
    commenter_tok = ensure_user_login(commenter_name)
    rep1_tok = ensure_user_login(reporter1_name)
    rep2_tok = ensure_user_login(reporter2_name)
    check("普通用户初始角色为 USER", role_of(author_tok) == "USER", role_of(author_tok))

    # ---------------- 准备内容 ----------------
    content = "# E2E 社区内容\n\n这是一篇用于验证举报、申诉与审核记录的测试文章。"
    a_id = publish_article(author_tok, mod1_tok, f"举报测试文章A {STAMP}", content)
    b_id = publish_article(mod2_tok, primary_tok, f"审核员本人文章B {STAMP}", content)
    d_id = publish_article(author_tok, mod1_tok, f"直接下架文章D {STAMP}", content)
    e_id = publish_article(author_tok, mod1_tok, f"申诉恢复文章E {STAMP}", content)
    f_id = publish_article(author_tok, mod1_tok, f"直属评论删除文章F {STAMP}", content)
    check("发布五篇测试文章", all(bool(x) for x in [a_id, b_id, d_id, e_id, f_id]))
    c_id = create_article(author_tok, f"待驳回草稿C {STAMP}", content)
    submit_article(author_tok, c_id)
    st, body = call("POST", f"/community/admin/articles/{c_id}/reject", {"reason": "请补充实用信息"}, mod1_tok)
    check("审核员可驳回文章（ARTICLE_REJECT）", st == 200 and body.get("code") == 0, body)
    _, c_detail = call("GET", f"/community/articles/{c_id}", token=author_tok)
    check("驳回后文章为 REJECTED 且带原因", (c_detail.get("data") or {}).get("status") == "REJECTED"
          and "补充实用信息" in ((c_detail.get("data") or {}).get("rejectReason") or ""), c_detail)

    c1_id = add_comment(commenter_tok, a_id, "这是可能违规的评论 c1")
    c2_id = add_comment(commenter_tok, a_id, "这是正常评论 c2")
    c4_id = add_comment(commenter_tok, b_id, "这是审核员文章下的评论 c4")
    check("准备评论 c1/c2/c4", all(bool(x) for x in [c1_id, c2_id, c4_id]))

    # ---------------- 0 权限入口 ----------------
    st, body = call("GET", "/community/admin/reports", token=author_tok)
    check("普通用户访问举报队列被 403/20003 拒绝", st == 403 and body.get("code") == 20003, body)
    st, body = call("GET", "/community/admin/appeals", token=author_tok)
    check("普通用户访问申诉队列被 403/20003 拒绝", st == 403 and body.get("code") == 20003, body)
    st, body = call("GET", "/community/admin/moderation-audit", token=author_tok)
    check("普通用户访问审核记录被 403/20003 拒绝", st == 403 and body.get("code") == 20003, body)
    st, body = call("POST", "/community/reports",
                    {"targetType": "ARTICLE", "targetId": a_id, "reasonCode": "ILLEGAL"})
    check("未登录举报返回 401", st == 401 and body.get("code") in (20001, 20002), f"http={st} {body}")

    # ---------------- 1 举报校验 ----------------
    st, body = create_report(rep1_tok, "ARTICLE", c_id, "ILLEGAL", "已驳回文章不可举报")
    check("举报未公开（REJECTED）文章被 400/30308 拒绝", st == 400 and body.get("code") == 30308, f"http={st} {body}")
    st, body = create_report(rep1_tok, "COMMENT", "999999999999999999", "PRIVACY", "不存在")
    check("举报不存在评论被 400/30308 拒绝", st == 400 and body.get("code") == 30308, f"http={st} {body}")
    st, body = call("POST", "/community/reports",
                    {"targetType": "USER", "targetId": a_id, "reasonCode": "ILLEGAL", "detail": "x"}, rep1_tok)
    check("非法 targetType 返回 10001", body.get("code") == 10001, body)
    st, body = create_report(rep1_tok, "ARTICLE", a_id, "SPAM", "不存在的类型")
    check("非法 reasonCode 返回 10001", body.get("code") == 10001, body)
    st, body = create_report(rep1_tok, "ARTICLE", a_id, "OTHER", "   ")
    check("OTHER 无补充说明返回 10001", body.get("code") == 10001, body)
    st, body = create_report(rep1_tok, "ARTICLE", a_id, "ILLEGAL", "x" * 501)
    check("补充说明超过 500 字返回 400/10002", st == 400 and body.get("code") == 10002, f"http={st} {body}")

    r_a1 = report_ok("reporter1 举报文章 A（ILLEGAL/HIGH）", rep1_tok, "ARTICLE", a_id, "ILLEGAL",
                     "涉嫌违法导流")
    check("举报响应含风险/状态/目标上下文且不含举报人身份",
          r_a1.get("riskLevel") == "HIGH" and r_a1.get("status") == "PENDING"
          and r_a1.get("targetType") == "ARTICLE" and "举报测试文章A" in (r_a1.get("articleTitle") or "")
          and bool(r_a1.get("targetPreview")) and "reporterId" not in json.dumps(r_a1, ensure_ascii=False), r_a1)
    ra1 = str(r_a1["id"])
    r_a2 = report_ok("reporter2 举报文章 A（PRIVACY/HIGH）", rep2_tok, "ARTICLE", a_id, "PRIVACY",
                     "疑似泄露隐私")
    ra2 = str(r_a2["id"])
    r_c1a = report_ok("reporter1 举报评论 c1（PRIVACY/MEDIUM）", rep1_tok, "COMMENT", c1_id, "PRIVACY",
                      "评论泄露隐私")
    rc1a = str(r_c1a["id"])
    r_c1b = report_ok("reporter2 举报评论 c1（FRAUD_AD/MEDIUM）", rep2_tok, "COMMENT", c1_id, "FRAUD_AD",
                      "评论广告诈骗")
    rc1b = str(r_c1b["id"])
    r_b = report_ok("reporter1 举报文章 B（VIOLENCE/HIGH）", rep1_tok, "ARTICLE", b_id, "VIOLENCE",
                    "含有暴力描述")
    rb = str(r_b["id"])
    r_c4 = report_ok("reporter1 举报文章 B 下评论 c4（PRIVACY/HIGH）", rep1_tok, "COMMENT", c4_id,
                     "PRIVACY", "评论泄露隐私")
    rc4 = str(r_c4["id"])
    r_dlow = report_ok("reporter2 举报文章 D（OTHER/LOW）", rep2_tok, "ARTICLE", d_id, "OTHER",
                       "自定义问题描述")
    rdlow = str(r_dlow["id"])
    check("OTHER 类型风险为 LOW", r_dlow.get("riskLevel") == "LOW", r_dlow)
    r_dhigh = report_ok("reporter1 举报文章 D（ILLEGAL/HIGH）", rep1_tok, "ARTICLE", d_id, "ILLEGAL",
                        "违法内容")
    rdhigh = str(r_dhigh["id"])

    st, body = create_report(rep1_tok, "ARTICLE", a_id, "FALSE_INFO", "重复举报")
    check("同一用户同对象重复举报被 409/30307 拒绝", st == 409 and body.get("code") == 30307,
          f"http={st} {body}")
    st, body = call("POST", f"/community/admin/reports/{ra1}/resolve",
                    {"decision": "DISMISS", "note": "x"}, author_tok)
    check("普通用户处理举报被 403/20003 拒绝", st == 403 and body.get("code") == 20003, body)

    st, my_body = call("GET", "/community/me/reports?page=1&size=50&status=PENDING", token=rep1_tok)
    recs = (my_body.get("data") or {}).get("records") or []
    check("我的举报含本人记录且不含他人记录",
          find(recs, ra1) is not None and find(recs, ra2) is None, [r.get("id") for r in recs])
    check("我的举报响应不泄露举报人/处理人身份字段",
          "reporterId" not in json.dumps(my_body, ensure_ascii=False)
          and "reporterName" not in json.dumps(my_body, ensure_ascii=False), "leaked identity field")

    st, q_body = admin_reports(mod1_tok, "PENDING")
    q_recs = (q_body.get("data") or {}).get("records") or []
    q_ids = [str(r.get("id")) for r in q_recs]
    check("审核员可读取举报队列", st == 200 and q_body.get("code") == 0 and len(q_ids) >= 8, q_body)
    check("待处理队列按风险排序（HIGH 先于 MEDIUM 先于 LOW）",
          all(x in q_ids for x in [ra1, ra2, rc1a, rc1b, rb, rc4, rdlow, rdhigh])
          and q_ids.index(rdhigh) < q_ids.index(rdlow)
          and q_ids.index(ra1) < q_ids.index(rc1a)
          and q_ids.index(rb) < q_ids.index(rdlow), q_ids)
    q_ra1 = find(q_recs, ra1) or {}
    check("队列包含目标上下文/可处置标志，且不含举报人身份",
          bool(q_ra1.get("articleTitle")) and bool(q_ra1.get("targetPreview"))
          and q_ra1.get("targetActionable") is True
          and "reporterId" not in json.dumps(q_body, ensure_ascii=False)
          and "reporterName" not in json.dumps(q_body, ensure_ascii=False), q_ra1)
    check("mod1 非涉事作者：无回避提示",
          (find(q_recs, rb) or {}).get("handleBlockedReason") is None
          and (find(q_recs, rc4) or {}).get("handleBlockedReason") is None,
          find(q_recs, rb))
    _, mod2_q_body = admin_reports(mod2_tok, "PENDING")
    mod2_recs = (mod2_q_body.get("data") or {}).get("records") or []
    check("文章作者兼审核员 mod2：本人文章举报与文章下评论举报均提示回避",
          bool((find(mod2_recs, rb) or {}).get("handleBlockedReason"))
          and bool((find(mod2_recs, rc4) or {}).get("handleBlockedReason")),
          [(r.get("id"), r.get("handleBlockedReason")) for r in mod2_recs if r.get("handleBlockedReason")])
    st, body = admin_reports(mod1_tok, "WHATEVER")
    check("举报列表非法状态返回 10001", body.get("code") == 10001, body)

    # ---------------- 2 回避与处理校验 ----------------
    st, body = call("POST", f"/community/admin/reports/{rb}/resolve",
                    {"decision": "DISMISS", "note": "不该成功"}, mod2_tok)
    check("作者兼审核员处理本人文章举报被 403/30313 拒绝", st == 403 and body.get("code") == 30313,
          f"http={st} {body}")
    st, body = call("POST", f"/community/admin/reports/{rc4}/resolve",
                    {"decision": "DISMISS", "note": "不该成功"}, mod2_tok)
    check("审核员处理本人文章下评论的举报被 403/30313 拒绝", st == 403 and body.get("code") == 30313,
          f"http={st} {body}")
    st, body = call("POST", f"/community/admin/reports/{ra1}/resolve",
                    {"decision": "DISMISS", "note": "   "}, mod1_tok)
    check("处理说明为空返回 400/10002", st == 400 and body.get("code") == 10002, f"http={st} {body}")
    st, body = call("POST", f"/community/admin/reports/{ra1}/resolve",
                    {"decision": "BAN", "note": "非法决策"}, mod1_tok)
    check("非法决策返回 10001", body.get("code") == 10001, body)
    st, body = call("POST", f"/community/admin/reports/{ra1}/resolve",
                    {"decision": "REMOVE_COMMENT", "note": "类型不匹配"}, mod1_tok)
    check("文章举报使用 REMOVE_COMMENT 返回 10001", body.get("code") == 10001, body)
    check("回避/参数失败后举报仍待处理",
          (find(my_reports(rep1_tok, "PENDING"), ra1) or {}).get("status") == "PENDING")

    # ---------------- 3 不受理 -> 释放 active_key ----------------
    st, body = call("POST", f"/community/admin/reports/{ra2}/resolve",
                    {"decision": "DISMISS", "note": "举报不成立"}, mod1_tok)
    d2 = body.get("data") or {}
    check("不受理成功 -> DISMISSED 且记录说明",
          st == 200 and body.get("code") == 0 and d2.get("status") == "DISMISSED"
          and d2.get("decision") == "DISMISS" and d2.get("resolution") == "举报不成立"
          and bool(d2.get("handledAt")), body)
    r_a2b = report_ok("不受理后同一用户可再次举报同对象", rep2_tok, "ARTICLE", a_id, "PRIVACY",
                      "再次举报")
    ra2b = str(r_a2b["id"])
    check("不受理结果对举报人可见",
          (find(my_reports(rep2_tok), ra2) or {}).get("status") == "DISMISSED"
          and (find(my_reports(rep2_tok), ra2) or {}).get("resolution") == "举报不成立")

    # ---------------- 4 删除评论 -> 自动关闭 -> 申诉撤销恢复 ----------------
    _, a_detail_before = call("GET", f"/community/articles/{a_id}", token=author_tok)
    check("处置前文章 A 评论数=2", (a_detail_before.get("data") or {}).get("commentCount") == 2,
          a_detail_before)
    st, body = call("POST", f"/community/admin/reports/{rc1a}/resolve",
                    {"decision": "REMOVE_COMMENT", "note": "评论违规"}, mod1_tok)
    check("处理评论举报 -> 删除评论、举报 RESOLVED",
          st == 200 and body.get("code") == 0 and (body.get("data") or {}).get("status") == "RESOLVED"
          and (body.get("data") or {}).get("decision") == "REMOVE_COMMENT", body)
    st, cl = call("GET", f"/community/articles/{a_id}/comments?page=1&size=20", token=rep1_tok)
    c_recs = (cl.get("data") or {}).get("records") or []
    check("被删评论不再出现在公开评论列表",
          find(c_recs, c1_id) is None and find(c_recs, c2_id) is not None, [r.get("id") for r in c_recs])
    _, a_detail_after = call("GET", f"/community/articles/{a_id}", token=author_tok)
    check("删除评论后文章 A commentCount=1",
          (a_detail_after.get("data") or {}).get("commentCount") == 1, a_detail_after)
    check("同目标其余待处理举报自动关闭为 RESOLVED",
          (find(my_reports(rep2_tok), rc1b) or {}).get("status") == "RESOLVED"
          and "同一内容已在举报" in ((find(my_reports(rep2_tok), rc1b) or {}).get("resolution") or ""),
          find(my_reports(rep2_tok), rc1b))
    st, elig_body = call("GET", "/community/me/appeals/eligible", token=commenter_tok)
    elig = elig_body.get("data") or []
    c1_action = next((a for a in elig if a.get("targetType") == "COMMENT" and str(a.get("targetId")) == c1_id), None)
    check("评论作者可申诉处置（COMMENT_REMOVE，含原因与 7 天截止）",
          st == 200 and c1_action is not None and c1_action.get("actionType") == "COMMENT_REMOVE"
          and c1_action.get("reason") == "评论违规" and bool(c1_action.get("appealDeadline")), elig_body)
    c1_action_id = str((c1_action or {}).get("id"))
    _, author_elig = call("GET", "/community/me/appeals/eligible", token=author_tok)
    check("文章作者（非评论作者）看不到该评论处置的申诉入口",
          all(str(a.get("id")) != c1_action_id for a in (author_elig.get("data") or [])), author_elig)
    _, rep_elig = call("GET", "/community/me/appeals/eligible", token=rep1_tok)
    check("举报人看不到该评论处置的申诉入口",
          all(str(a.get("id")) != c1_action_id for a in (rep_elig.get("data") or [])), rep_elig)
    st, body = call("POST", "/community/appeals", {"actionId": c1_action_id, "reason": "代申诉"}, author_tok)
    check("非被处置内容作者本人提交申诉被 403/20003 拒绝", st == 403 and body.get("code") == 20003, body)
    st, body = call("POST", "/community/appeals", {"actionId": c1_action_id, "reason": "  "}, commenter_tok)
    check("申诉说明为空返回 400/10002", st == 400 and body.get("code") == 10002, f"http={st} {body}")
    st, body = call("POST", "/community/appeals", {"actionId": c1_action_id, "reason": "我没有违规"},
                    commenter_tok)
    appeal_c1_data = body.get("data") or {}
    check("评论作者提交申诉成功 -> PENDING_REVIEW",
          st == 200 and body.get("code") == 0 and appeal_c1_data.get("status") == "PENDING_REVIEW"
          and appeal_c1_data.get("actionType") == "COMMENT_REMOVE"
          and str(appeal_c1_data.get("actionId")) == c1_action_id
          and "reviewerId" not in json.dumps(appeal_c1_data, ensure_ascii=False), body)
    appeal_c1 = str(appeal_c1_data.get("id"))
    st, body = call("POST", "/community/appeals", {"actionId": c1_action_id, "reason": "再次申诉"},
                    commenter_tok)
    check("同一处置重复申诉被 409/30312 拒绝", st == 409 and body.get("code") == 30312, f"http={st} {body}")
    _, elig_after = call("GET", "/community/me/appeals/eligible", token=commenter_tok)
    check("已申诉处置不再出现在可申诉列表",
          all(str(a.get("id")) != c1_action_id for a in (elig_after.get("data") or [])))
    st, apreq = admin_appeals(mod1_tok, "ALL")
    apreq_recs = (apreq.get("data") or {}).get("records") or []
    ap1 = find(apreq_recs, appeal_c1) or {}
    check("原处置人视角：申诉记录提示回避且不可复核",
          ap1.get("canReview") is False and bool(ap1.get("reviewBlockedReason")), ap1)
    _, apreq2 = admin_appeals(mod2_tok, "PENDING_REVIEW")
    ap1_mod2 = find((apreq2.get("data") or {}).get("records") or [], appeal_c1) or {}
    check("其他审核员视角：申诉可复核", ap1_mod2.get("canReview") is True, ap1_mod2)
    st, body = call("POST", f"/community/admin/appeals/{appeal_c1}/review",
                    {"decision": "OVERTURN", "note": "原处置人不能复核"}, mod1_tok)
    check("原处置人复核申诉被 403/30313 拒绝", st == 403 and body.get("code") == 30313, f"http={st} {body}")
    st, body = call("POST", f"/community/admin/appeals/{appeal_c1}/review",
                    {"decision": "OVERTURN", "note": "误判，恢复评论"}, mod2_tok)
    check("其他审核员复核撤销 -> OVERTURNED",
          st == 200 and body.get("code") == 0 and (body.get("data") or {}).get("status") == "OVERTURNED", body)
    _, my_appeals_body = call("GET", "/community/me/appeals?page=1&size=50", token=commenter_tok)
    my_appeals = (my_appeals_body.get("data") or {}).get("records") or []
    check("我的申诉显示撤销/复核说明，且不含复核人身份字段",
          (find(my_appeals, appeal_c1) or {}).get("status") == "OVERTURNED"
          and (find(my_appeals, appeal_c1) or {}).get("reviewNote") == "误判，恢复评论"
          and "reviewerId" not in json.dumps(my_appeals_body, ensure_ascii=False), my_appeals_body)
    _, cl_after = call("GET", f"/community/articles/{a_id}/comments?page=1&size=20", token=rep1_tok)
    c_recs_after = (cl_after.get("data") or {}).get("records") or []
    check("撤销申诉后评论 c1 恢复展示且总数恢复为 2",
          find(c_recs_after, c1_id) is not None and (cl_after.get("data") or {}).get("total") == 2,
          cl_after)
    _, a_detail_restored = call("GET", f"/community/articles/{a_id}", token=author_tok)
    check("恢复评论后文章 A commentCount=2",
          (a_detail_restored.get("data") or {}).get("commentCount") == 2, a_detail_restored)
    st, body = call("POST", f"/community/admin/appeals/{appeal_c1}/review",
                    {"decision": "UPHOLD", "note": "重复复核"}, mod2_tok)
    check("重复复核已处理申诉被 409/30310 拒绝", st == 409 and body.get("code") == 30310, f"http={st} {body}")

    # ---------------- 5 举报下架文章 -> 并发 UPHOLD ----------------
    st, body = call("POST", f"/community/admin/reports/{ra1}/resolve",
                    {"decision": "TAKEDOWN_ARTICLE", "note": "内容违规下架"}, mod1_tok)
    check("处理文章举报 -> 下架并 RESOLVED",
          st == 200 and body.get("code") == 0 and (body.get("data") or {}).get("status") == "RESOLVED"
          and (body.get("data") or {}).get("decision") == "TAKEDOWN_ARTICLE", body)
    check("同文章其余待处理举报（reporter2 再次举报）自动 RESOLVED",
          (find(my_reports(rep2_tok), ra2b) or {}).get("status") == "RESOLVED"
          and "同一内容已在举报" in ((find(my_reports(rep2_tok), ra2b) or {}).get("resolution") or ""),
          find(my_reports(rep2_tok), ra2b))
    st, pub = call("GET", f"/community/articles?keyword={STAMP}&size=50", token=rep1_tok)
    check("下架文章从公开列表消失",
          all(str(x.get("id")) != a_id for x in ((pub.get("data") or {}).get("records") or [])), pub)
    st, body = call("GET", f"/community/articles/{a_id}", token=rep1_tok)
    check("下架文章对他人不可见（30301）", body.get("code") == 30301, body)
    _, own_admin = call("GET", f"/community/articles/{a_id}", token=author_tok)
    check("作者仍能看到下架状态与原因",
          (own_admin.get("data") or {}).get("status") == "ARCHIVED"
          and (own_admin.get("data") or {}).get("rejectReason") == "内容违规下架", own_admin)
    _, author_elig2 = call("GET", "/community/me/appeals/eligible", token=author_tok)
    a_actions = [a for a in (author_elig2.get("data") or [])
                 if a.get("targetType") == "ARTICLE" and str(a.get("targetId")) == a_id]
    a_action = a_actions[0] if a_actions else {}
    check("被下架文章作者可申诉（ARTICLE_TAKEDOWN）",
          a_action.get("actionType") == "ARTICLE_TAKEDOWN" and a_action.get("reason") == "内容违规下架",
          author_elig2)
    a_action_id = str(a_action.get("id"))
    st, body = call("POST", "/community/appeals", {"actionId": a_action_id, "reason": "这是正常游记"},
                    author_tok)
    appeal_a = str((body.get("data") or {}).get("id"))
    check("文章作者提交申诉成功", st == 200 and body.get("code") == 0 and bool(appeal_a), body)
    st, body = call("POST", f"/community/admin/appeals/{appeal_a}/review",
                    {"decision": "UPHOLD", "note": "原处置人"}, mod1_tok)
    check("原处置人复核文章申诉被 403/30313 拒绝", st == 403 and body.get("code") == 30313, body)
    barrier = threading.Barrier(2)

    def uphold(actor_tok):
        barrier.wait()
        return call("POST", f"/community/admin/appeals/{appeal_a}/review",
                    {"decision": "UPHOLD", "note": "并发复核维持"}, actor_tok)

    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
        results = list(ex.map(uphold, [mod2_tok, primary_tok]))
    check("并发复核同一申诉仅一个成功，另一个 409/30310",
          sum(1 for s, b in results if s == 200 and b.get("code") == 0) == 1
          and sorted(s for s, _ in results) == [200, 409]
          and all(b.get("code") == 30310 for s, b in results if s == 409),
          [(s, b.get("code")) for s, b in results])
    _, own_admin2 = call("GET", f"/community/articles/{a_id}", token=author_tok)
    check("维持原处置后文章仍为 ARCHIVED",
          (own_admin2.get("data") or {}).get("status") == "ARCHIVED", own_admin2)
    _, author_elig3 = call("GET", "/community/me/appeals/eligible", token=author_tok)
    check("已申诉处置不再出现在可申诉列表",
          all(str(a.get("id")) != a_action_id for a in (author_elig3.get("data") or [])))
    st, body = call("POST", "/community/appeals", {"actionId": a_action_id, "reason": "再次申诉"}, author_tok)
    check("已复核处置再次申诉被 409/30312 拒绝", st == 409 and body.get("code") == 30312, body)
    st, body = create_report(rep1_tok, "ARTICLE", a_id, "ILLEGAL", "已下架后再次举报")
    check("已下架文章不可再举报（400/30308）", st == 400 and body.get("code") == 30308, f"http={st} {body}")

    # ---------------- 6 并发重复举报 + 申诉撤销恢复（E） ----------------
    barrier_d = threading.Barrier(2)

    def report_e():
        barrier_d.wait()
        return create_report(rep2_tok, "ARTICLE", e_id, "FRAUD_AD", "并发广告诈骗举报")

    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
        res = list(ex.map(lambda _: report_e(), range(2)))
    ok_reports = [(s, b) for s, b in res if s == 200 and b.get("code") == 0]
    check("并发重复举报仅一条成功，另一条 409/30307",
          len(ok_reports) == 1 and sum(1 for s, b in res if s == 409 and b.get("code") == 30307) == 1,
          [(s, b.get("code")) for s, b in res])
    re_id = str(((ok_reports[0][1].get("data") or {}) if ok_reports else {}).get("id") or "")
    st, body = call("POST", f"/community/admin/reports/{re_id}/resolve",
                    {"decision": "TAKEDOWN_ARTICLE", "note": "临时下架"}, mod1_tok)
    check("并发举报胜出条可被下架处理", st == 200 and body.get("code") == 0, body)
    _, own_e = call("GET", f"/community/articles/{e_id}", token=rep1_tok)
    check("文章 E 下架后他人不可读（30301）", own_e.get("code") == 30301, own_e)
    _, author_elig_e = call("GET", "/community/me/appeals/eligible", token=author_tok)
    e_actions = [a for a in (author_elig_e.get("data") or [])
                 if a.get("targetType") == "ARTICLE" and str(a.get("targetId")) == e_id]
    e_action = e_actions[0] if e_actions else {}
    check("文章 E 作者可申诉", bool(e_action.get("id")), author_elig_e)
    st, body = call("POST", "/community/appeals", {"actionId": str(e_action.get("id")),
                    "reason": "误判，请求恢复"}, author_tok)
    appeal_e = str((body.get("data") or {}).get("id"))
    check("文章 E 申诉提交成功", st == 200 and body.get("code") == 0 and bool(appeal_e), body)
    st, body = call("POST", f"/community/admin/appeals/{appeal_e}/review",
                    {"decision": "OVERTURN", "note": "撤销下架，恢复展示"}, mod2_tok)
    check("复核撤销文章下架 -> OVERTURNED",
          st == 200 and body.get("code") == 0 and (body.get("data") or {}).get("status") == "OVERTURNED", body)
    st, pub_e = call("GET", f"/community/articles/{e_id}", token=rep1_tok)
    check("撤销后文章 E 恢复 PUBLISHED 且无下架原因",
          st == 200 and pub_e.get("code") == 0 and (pub_e.get("data") or {}).get("status") == "PUBLISHED"
          and not (pub_e.get("data") or {}).get("rejectReason"), pub_e)
    _, pub_list_e = call("GET", f"/community/articles?keyword={STAMP}&size=50", token=rep1_tok)
    check("恢复后的文章 E 重新出现在公开列表",
          any(str(x.get("id")) == e_id for x in ((pub_list_e.get("data") or {}).get("records") or [])),
          pub_list_e)

    # ---------------- 7 直接下架 -> 申诉期限过期（D） ----------------
    st, body = call("POST", f"/community/admin/articles/{d_id}/takedown",
                    {"reason": "直接下架测试"}, mod1_tok)
    check("既有直接下架接口仍可用", st == 200 and body.get("code") == 0, body)
    _, own_d = call("GET", f"/community/articles/{d_id}", token=author_tok)
    check("直接下架后文章 D 为 ARCHIVED 且原因保留",
          (own_d.get("data") or {}).get("status") == "ARCHIVED"
          and (own_d.get("data") or {}).get("rejectReason") == "直接下架测试", own_d)
    _, author_elig_d = call("GET", "/community/me/appeals/eligible", token=author_tok)
    d_actions = [a for a in (author_elig_d.get("data") or [])
                 if a.get("targetType") == "ARTICLE" and str(a.get("targetId")) == d_id]
    d_action = d_actions[0] if d_actions else {}
    check("直接下架同样生成可申诉处置",
          d_action.get("actionType") == "ARTICLE_TAKEDOWN" and d_action.get("reason") == "直接下架测试",
          author_elig_d)
    d_action_id = str(d_action.get("id"))
    sql(f"UPDATE t_moderation_action SET appeal_deadline = DATE_SUB(NOW(), INTERVAL 1 MINUTE) "
        f"WHERE id = {int(d_action_id)}")
    st, body = call("POST", "/community/appeals", {"actionId": d_action_id, "reason": "迟到的申诉"},
                    author_tok)
    check("超过 7 天申诉期限被 409/30311 拒绝", st == 409 and body.get("code") == 30311, f"http={st} {body}")
    _, author_elig_d2 = call("GET", "/community/me/appeals/eligible", token=author_tok)
    check("过期处置不在可申诉列表",
          all(str(a.get("id")) != d_action_id for a in (author_elig_d2.get("data") or [])))

    # ---------------- 8 文章作者直接删除他人评论 -> 申诉恢复（F） ----------------
    c6_id = add_comment(commenter_tok, f_id, "文章 F 下待删除评论 c6")
    st, body = call("DELETE", f"/community/comments/{c6_id}", token=author_tok)
    check("文章作者删除他人评论成功（既有接口）", st == 200 and body.get("code") == 0, body)
    _, elig_f_body = call("GET", "/community/me/appeals/eligible", token=commenter_tok)
    f_actions = [a for a in (elig_f_body.get("data") or [])
                 if a.get("targetType") == "COMMENT" and str(a.get("targetId")) == c6_id]
    f_action = f_actions[0] if f_actions else {}
    check("文章作者删除评论也生成 COMMENT_REMOVE 可申诉处置",
          f_action.get("actionType") == "COMMENT_REMOVE", elig_f_body)
    st, body = call("POST", "/community/appeals",
                    {"actionId": str(f_action.get("id")), "reason": "请求恢复评论"}, commenter_tok)
    appeal_f = str((body.get("data") or {}).get("id"))
    check("评论作者对被文章作者删除的评论申诉成功", st == 200 and body.get("code") == 0 and bool(appeal_f), body)
    st, body = call("POST", f"/community/admin/appeals/{appeal_f}/review",
                    {"decision": "OVERTURN", "note": "恢复评论"}, mod1_tok)
    check("非原处置人复核撤销评论删除成功",
          st == 200 and body.get("code") == 0 and (body.get("data") or {}).get("status") == "OVERTURNED", body)
    _, f_comments = call("GET", f"/community/articles/{f_id}/comments?page=1&size=20", token=commenter_tok)
    check("申诉撤销后评论 c6 恢复可见",
          find((f_comments.get("data") or {}).get("records") or [], c6_id) is not None, f_comments)
    c7_id = add_comment(author_tok, f_id, "作者自己的评论 c7")
    st, body = call("DELETE", f"/community/comments/{c7_id}", token=author_tok)
    check("评论作者删除自己的评论成功", st == 200 and body.get("code") == 0, body)
    _, author_elig_c7 = call("GET", "/community/me/appeals/eligible", token=author_tok)
    check("自删评论不生成可申诉处置",
          all(not (a.get("targetType") == "COMMENT" and str(a.get("targetId")) == c7_id)
              for a in (author_elig_c7.get("data") or [])), author_elig_c7)

    # ---------------- 9 并发处理同一举报（c4，mod2 已回避） ----------------
    barrier_r = threading.Barrier(2)

    def resolve_c4(actor_tok, note):
        barrier_r.wait()
        return call("POST", f"/community/admin/reports/{rc4}/resolve",
                    {"decision": "DISMISS", "note": note}, actor_tok)

    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
        futs = [ex.submit(resolve_c4, mod1_tok, "并发不受理-1"),
                ex.submit(resolve_c4, primary_tok, "并发不受理-2")]
        rres = [f.result() for f in futs]
    check("并发处理同一举报仅一个成功，另一个 409/30306",
          sum(1 for s, b in rres if s == 200 and b.get("code") == 0) == 1
          and sorted(s for s, _ in rres) == [200, 409]
          and all(b.get("code") == 30306 for s, b in rres if s == 409),
          [(s, b.get("code")) for s, b in rres])
    st, q_all = admin_reports(mod1_tok, "ALL")
    rc4_done = find((q_all.get("data") or {}).get("records") or [], rc4) or {}
    check("并发处理后的举报终态为 DISMISSED", rc4_done.get("status") == "DISMISSED", rc4_done)

    # ---------------- 10 审核记录（内容、筛选、触发器、身份） ----------------
    st, audit_body = call("GET", "/community/admin/moderation-audit?page=1&size=50", token=mod1_tok)
    audit_recs = (audit_body.get("data") or {}).get("records") or []
    actions = {r.get("action") for r in audit_recs}
    need = {"ARTICLE_APPROVE", "ARTICLE_REJECT", "ARTICLE_TAKEDOWN", "ARTICLE_RESTORE",
            "COMMENT_REMOVE", "COMMENT_RESTORE", "REPORT_DISMISS", "REPORT_RESOLVE", "APPEAL_REVIEW"}
    check("审核记录覆盖通过/驳回/下架/恢复/评论移除/恢复/举报/申诉全部动作",
          st == 200 and need.issubset(actions), f"missing={sorted(need - actions)} have={sorted(actions)}")
    check("审核记录含操作人/对象/前后状态/时间字段",
          all(all(k in r for k in ("id", "actorId", "action", "targetType", "targetId",
                                   "beforeStatus", "afterStatus", "createTime")) for r in audit_recs[:5]),
          audit_recs[:1])
    check("审核记录响应不含密码与 bootstrap token",
          all(x not in json.dumps(audit_body, ensure_ascii=False)
              for x in [PASSWORD, PRIMARY_TOKEN, SECONDARY_TOKEN]), "sensitive value leaked")
    st, filter_body = call("GET", "/community/admin/moderation-audit?page=1&size=50&action=COMMENT_REMOVE",
                           token=mod1_tok)
    filter_recs = (filter_body.get("data") or {}).get("records") or []
    check("审核记录按动作筛选有效",
          st == 200 and len(filter_recs) >= 2 and all(r.get("action") == "COMMENT_REMOVE" for r in filter_recs),
          filter_body)
    st, body = call("GET", "/community/admin/moderation-audit?action=HACK", token=mod1_tok)
    check("审核记录非法动作筛选返回 10001", body.get("code") == 10001, body)
    st, body = call("GET", "/community/admin/moderation-audit?targetType=USER", token=mod1_tok)
    check("审核记录非法对象类型筛选返回 10001", body.get("code") == 10001, body)
    sample_audit_id = str((audit_recs[0] if audit_recs else {}).get("id") or "0")
    ok_update_blocked = sql_expect_error(
        f"UPDATE t_moderation_audit_log SET reason = 'TAMPERED' WHERE id = {int(sample_audit_id)}",
        "append-only")
    check("数据库触发器阻止 UPDATE 审核记录", ok_update_blocked, "UPDATE was not blocked")
    ok_delete_blocked = sql_expect_error(
        f"DELETE FROM t_moderation_audit_log WHERE id = {int(sample_audit_id)}", "append-only")
    check("数据库触发器阻止 DELETE 审核记录", ok_delete_blocked, "DELETE was not blocked")
    st, all_reports = admin_reports(mod1_tok, "ALL")
    check("审核台举报列表不暴露举报人身份字段",
          "reporterId" not in json.dumps(all_reports, ensure_ascii=False)
          and "reporterName" not in json.dumps(all_reports, ensure_ascii=False), "leaked reporter identity")
    _, all_appeals = admin_appeals(mod1_tok, "ALL")
    check("审核台申诉列表不暴露举报人身份字段",
          "reporterId" not in json.dumps(all_appeals, ensure_ascii=False)
          and "reporterName" not in json.dumps(all_appeals, ensure_ascii=False), "leaked reporter identity")

    # ---------------- 结果 ----------------
    passed = sum(1 for _, ok, _ in RESULTS if ok)
    failed = [(n, d) for n, ok, d in RESULTS if not ok]
    print(f"\n共 {len(RESULTS)} 项检查：PASS {passed} / FAIL {len(failed)}")
    if failed:
        print("失败项：")
        for n, d in failed:
            print(f" - {n}: {d[:400]}")
    print(f"ARTIFACTS stamp={STAMP} report_sample={ra1} action_sample={c1_action_id} appeal_sample={appeal_c1}")
    return 0 if not failed else 1


if __name__ == "__main__":
    raise SystemExit(main())

