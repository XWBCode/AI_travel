"""S2-5 社区审核与治理通知闭环的真实 API E2E。

前提：backend-java 以 test profile 指向独立空测试库 ai_travel_test（默认 http://localhost:8091/api），
V1..V13 已应用；bootstrap 配置来自 .tools/s22-e2e-secrets.json。只允许 *_test 库。

覆盖：文章发布/驳回/下架/恢复通知；评论通过/驳回/移除/恢复通知；举报结果（不受理/删评论/下架文章、
同目标其余举报自动关闭也通知各举报人）；申诉维持/撤销结果；通知身份不泄露；自删不发通知；
未读计数、单条已读幂等、越权已读 403、只看未读、全部已读。"""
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

BASE = os.environ.get("NOTIF_BASE_URL", "http://localhost:8091/api").rstrip("/")
ROOT = pathlib.Path(__file__).resolve().parents[2]
SECRETS = json.loads((ROOT / ".tools" / "s22-e2e-secrets.json").read_text(encoding="utf-8-sig"))
PRIMARY = SECRETS["primaryUser"]
SECONDARY = SECRETS["secondaryUser"]
PRIMARY_TOKEN = SECRETS["primaryToken"]
SECONDARY_TOKEN = SECRETS["secondaryToken"]
PASSWORD = "GovTest12345"
STAMP = str(int(time.time()))[-8:]
SCHEMA = os.environ.get("NOTIF_TEST_SCHEMA", "ai_travel_test")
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


def role_of(token: str) -> str:
    _, body = call("GET", "/auth/me", token=token)
    return (body.get("data") or {}).get("role")


def setup_admins() -> tuple[str, str]:
    primary_tok = ensure_user_login(PRIMARY)
    secondary_tok = ensure_user_login(SECONDARY)
    if role_of(primary_tok) != "ADMIN":
        st, status = call("GET", "/community/admin/bootstrap-status", token=primary_tok)
        if (status.get("data") or {}).get("phase") == "CLOSED":
            raise SystemExit(f"primary {PRIMARY} is not ADMIN but bootstrap is CLOSED; clean test DB")
        st, body = call("POST", "/community/admin/bootstrap/primary", {"password": PASSWORD},
                        token=primary_tok, headers={"X-Bootstrap-Token": PRIMARY_TOKEN})
        must("primary 双人初始化", st, body, lambda d: d.get("phase") == "PRIMARY_DONE")
    if role_of(secondary_tok) != "ADMIN":
        st, body = call("POST", "/community/admin/bootstrap/secondary", {"password": PASSWORD},
                        token=secondary_tok, headers={"X-Bootstrap-Token": SECONDARY_TOKEN})
        must("secondary 双人初始化关闭", st, body, lambda d: d.get("phase") == "CLOSED")
    return primary_tok, secondary_tok


def grant_moderator(username: str, primary_tok: str, secondary_tok: str) -> str:
    tok = ensure_user_login(username)
    st, body = call("POST", "/community/admin/role-requests",
                    {"action": "GRANT", "username": username, "role": "COMMUNITY_MODERATOR",
                     "reason": "S2-4 E2E"}, primary_tok)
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


def find(records: list[dict], rid) -> dict | None:
    for r in records:
        if str(r.get("id")) == str(rid):
            return r
    return None


def create_article(token: str, title: str, summary: str, content: str) -> str:
    st, body = call("POST", "/community/articles", {"title": title, "summary": summary,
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


def publish_article(author_token: str, approver_token: str, title: str, summary: str, content: str) -> str:
    article_id = create_article(author_token, title, summary, content)
    submit_article(author_token, article_id)
    approve_article(approver_token, article_id)
    return article_id


def add_comment(token: str, article_id: str, content: str) -> dict:
    st, body = call("POST", f"/community/articles/{article_id}/comments", {"content": content}, token)
    return must(f"新增评论 {content[:14]}", st, body, lambda d: bool(d.get("id")))


def get_article(token: str, article_id: str) -> tuple[int, dict]:
    st, body = call("GET", f"/community/articles/{article_id}", token=token)
    return st, body.get("data") or {}


def get_comments(token: str, article_id: str) -> dict:
    _, body = call("GET", f"/community/articles/{article_id}/comments?page=1&size=50", token=token)
    return body.get("data") or {}


def pending_queue(token: str, size: int = 50):
    return call("GET", f"/community/admin/comments/pending?page=1&size={size}", token=token)



def notifications(token: str, page: int = 1, size: int = 50, unread_only: bool = False):
    path = f"/notifications?page={page}&size={size}" + ("&unreadOnly=true" if unread_only else "")
    st, body = call("GET", path, token=token)
    data = body.get("data") or {}
    return st, body, data.get("records") or [], data.get("unreadCount")


def find_notif(records: list[dict], ntype: str | None = None, ref_id=None,
               body_contains: str | None = None) -> dict | None:
    for n in records:
        if ntype and n.get("type") != ntype:
            continue
        if ref_id is not None and str(n.get("refId")) != str(ref_id):
            continue
        if body_contains and body_contains not in (n.get("body") or ""):
            continue
        return n
    return None


def create_report(token: str, target_type: str, target_id: str, reason: str, detail: str = "") -> str:
    st, body = call("POST", "/community/reports",
                    {"targetType": target_type, "targetId": target_id, "reasonCode": reason,
                     "detail": detail}, token)
    return str(must("创建举报", st, body, lambda d: bool(d.get("id"))).get("id"))


def main() -> int:
    print(f"S2-5 通知闭环 E2E base={BASE} schema={SCHEMA} stamp={STAMP}")
    primary_tok, secondary_tok = setup_admins()
    m1_name, m2_name = f"nt_m1_{STAMP}", f"nt_m2_{STAMP}"
    m1_tok = grant_moderator(m1_name, primary_tok, secondary_tok)
    m2_tok = grant_moderator(m2_name, primary_tok, secondary_tok)
    author_name, commenter_name = f"nt_a_{STAMP}", f"nt_c_{STAMP}"
    rep1_name, rep2_name = f"nt_r1_{STAMP}", f"nt_r2_{STAMP}"
    author_tok = ensure_user_login(author_name)
    commenter_tok = ensure_user_login(commenter_name)
    rep1_tok = ensure_user_login(rep1_name)
    rep2_tok = ensure_user_login(rep2_name)
    check("测试角色就绪（2 审核员 + 4 普通用户）",
          role_of(m1_tok) == "COMMUNITY_MODERATOR" and role_of(m2_tok) == "COMMUNITY_MODERATOR"
          and all(role_of(t) == "USER" for t in [author_tok, commenter_tok, rep1_tok, rep2_tok]))

    # ---------------- 1 文章通过 / 驳回 / 直接下架 ----------------
    a_title = f"通知测试文章A {STAMP}"
    a_id = publish_article(author_tok, m1_tok, a_title, "安全摘要", "安静的公园散步路线。")
    st, body, recs, unread = notifications(author_tok)
    n = find_notif(recs, "COMMUNITY_ARTICLE_PUBLISHED", a_id) or {}
    check("文章通过 → 作者收到已发布通知（标题/正文/链接/refId/未读）",
          st == 200 and body.get("code") == 0 and n.get("title") == "游记已发布"
          and f"《{a_title}》" in (n.get("body") or "") and "已通过审核并公开展示" in (n.get("body") or "")
          and n.get("link") == f"/community/articles/{a_id}" and str(n.get("refId")) == a_id
          and n.get("read") is False and (unread or 0) >= 1 and bool(n.get("notificationId")), n)
    _, _, crecs, _ = notifications(commenter_tok)
    check("通知只发给当事人：无关用户没有该文章通知",
          find_notif(crecs, "COMMUNITY_ARTICLE_PUBLISHED", a_id) is None)

    b_id = create_article(author_tok, f"通知测试文章B {STAMP}", "待驳回", "简单内容")
    submit_article(author_tok, b_id)
    st, body = call("POST", f"/community/admin/articles/{b_id}/reject", {"reason": "缺少实用信息"}, m1_tok)
    check("文章驳回成功", st == 200 and body.get("code") == 0, body)
    _, _, recs, _ = notifications(author_tok)
    n = find_notif(recs, "COMMUNITY_ARTICLE_REJECTED", b_id) or {}
    check("文章驳回 → 作者收到原因与编辑入口",
          n.get("title") == "游记未通过审核" and "缺少实用信息" in (n.get("body") or "")
          and "重新提交" in (n.get("body") or "") and n.get("link") == f"/community/editor/{b_id}", n)

    c_id = publish_article(author_tok, m1_tok, f"通知测试文章C {STAMP}", "安全摘要", "安全的文章内容。")
    st, body = call("POST", f"/community/admin/articles/{c_id}/takedown", {"reason": "内容违规下架"}, m1_tok)
    check("直接下架成功", st == 200 and body.get("code") == 0, body)
    _, _, recs, _ = notifications(author_tok)
    n = find_notif(recs, "COMMUNITY_ARTICLE_TAKEDOWN", c_id) or {}
    check("文章下架 → 作者收到原因/7 天申诉提示/文章链接",
          n.get("title") == "游记已被下架" and "内容违规下架" in (n.get("body") or "")
          and "7 天" in (n.get("body") or "") and n.get("link") == f"/community/articles/{c_id}", n)

    # ---------------- 2 文章申诉：维持 / 撤销 ----------------
    _, elig_body = call("GET", "/community/me/appeals/eligible", token=author_tok)
    action_c = next((a for a in (elig_body.get("data") or [])
                     if a.get("targetType") == "ARTICLE" and str(a.get("targetId")) == c_id), None)
    check("下架文章可申诉（处置记录存在）", action_c is not None, elig_body)
    action_c_id = str((action_c or {}).get("id"))
    st, body = call("POST", "/community/appeals", {"actionId": action_c_id, "reason": "请求恢复"}, author_tok)
    appeal_c = str((body.get("data") or {}).get("id"))
    check("文章申诉提交成功", st == 200 and body.get("code") == 0 and bool(appeal_c), body)
    st, body = call("POST", f"/community/admin/appeals/{appeal_c}/review",
                    {"decision": "UPHOLD", "note": "维持下架决定"}, m2_tok)
    check("申诉维持复核成功", st == 200 and body.get("code") == 0, body)
    _, _, recs, _ = notifications(author_tok)
    n = find_notif(recs, "COMMUNITY_APPEAL_RESULT", appeal_c) or {}
    check("申诉维持 → 申诉结果通知（无恢复通知）",
          n.get("title") == "申诉复核结果" and "维持原处置" in (n.get("body") or "")
          and "维持下架决定" in (n.get("body") or "") and n.get("link") == "/community/reports"
          and find_notif(recs, "COMMUNITY_ARTICLE_RESTORED", c_id) is None, n)

    d_id = publish_article(author_tok, m1_tok, f"通知测试文章D {STAMP}", "安全摘要", "安全的文章内容。")
    st, body = call("POST", f"/community/admin/articles/{d_id}/takedown", {"reason": "误封测试"}, m1_tok)
    check("文章 D 下架成功（用于撤销申诉）", st == 200 and body.get("code") == 0, body)
    _, elig_body = call("GET", "/community/me/appeals/eligible", token=author_tok)
    action_d = next((a for a in (elig_body.get("data") or [])
                     if a.get("targetType") == "ARTICLE" and str(a.get("targetId")) == d_id), None)
    action_d_id = str((action_d or {}).get("id"))
    st, body = call("POST", "/community/appeals", {"actionId": action_d_id, "reason": "误判请求恢复"}, author_tok)
    appeal_d = str((body.get("data") or {}).get("id"))
    check("文章 D 申诉提交成功", st == 200 and body.get("code") == 0 and bool(appeal_d), body)
    st, body = call("POST", f"/community/admin/appeals/{appeal_d}/review",
                    {"decision": "OVERTURN", "note": "误判，恢复展示"}, m2_tok)
    check("文章 D 申诉撤销复核成功", st == 200 and body.get("code") == 0, body)
    _, _, recs, _ = notifications(author_tok)
    n1 = find_notif(recs, "COMMUNITY_APPEAL_RESULT", appeal_d) or {}
    n2 = find_notif(recs, "COMMUNITY_ARTICLE_RESTORED", d_id) or {}
    check("申诉撤销 → 申诉结果（撤销+复核说明）与文章恢复通知",
          n1.get("title") == "申诉复核结果" and "撤销并恢复展示" in (n1.get("body") or "")
          and "误判，恢复展示" in (n1.get("body") or "") and n1.get("link") == f"/community/articles/{d_id}"
          and n2.get("title") == "游记已恢复展示" and "恢复公开展示" in (n2.get("body") or "")
          and n2.get("link") == f"/community/articles/{d_id}", (n1, n2))

    # ---------------- 3 评论通过 / 驳回 / 申诉恢复 ----------------
    c_ok = add_comment(commenter_tok, a_id, "联系我 13800138000")
    c_ok_id = str(c_ok.get("id"))
    check("命中手机号规则的评论进入待审", c_ok.get("status") == "PENDING", c_ok)
    st, body = call("POST", f"/community/admin/comments/{c_ok_id}/review", {"decision": "APPROVE"}, m1_tok)
    check("人工通过待审评论成功", st == 200 and body.get("code") == 0, body)
    _, _, recs, _ = notifications(commenter_tok)
    n = find_notif(recs, "COMMUNITY_COMMENT_APPROVED", c_ok_id) or {}
    check("评论通过 → 评论作者收到通过通知",
          n.get("title") == "评论已通过复核" and f"《{a_title}》" in (n.get("body") or "")
          and "通过人工复核并公开展示" in (n.get("body") or "")
          and n.get("link") == f"/community/articles/{a_id}", n)

    c_bad = add_comment(commenter_tok, a_id, "加微信 abcde12345")
    c_bad_id = str(c_bad.get("id"))
    check("命中微信导流规则的评论进入待审", c_bad.get("status") == "PENDING", c_bad)
    st, body = call("POST", f"/community/admin/comments/{c_bad_id}/review",
                    {"decision": "REJECT", "note": "广告导流"}, m1_tok)
    check("人工驳回待审评论成功", st == 200 and body.get("code") == 0, body)
    _, _, recs, _ = notifications(commenter_tok)
    n = find_notif(recs, "COMMUNITY_COMMENT_REJECTED", c_bad_id) or {}
    check("评论驳回 → 评论作者收到原因/申诉提示/申诉页链接",
          n.get("title") == "评论未通过复核" and "广告导流" in (n.get("body") or "")
          and "7 天" in (n.get("body") or "") and n.get("link") == "/community/reports", n)
    _, elig_body = call("GET", "/community/me/appeals/eligible", token=commenter_tok)
    action_bad = next((a for a in (elig_body.get("data") or [])
                       if a.get("targetType") == "COMMENT" and str(a.get("targetId")) == c_bad_id), None)
    check("驳回待审评论生成可申诉处置", action_bad is not None, elig_body)
    st, body = call("POST", "/community/appeals",
                    {"actionId": str((action_bad or {}).get("id")), "reason": "请求恢复评论"}, commenter_tok)
    appeal_bad = str((body.get("data") or {}).get("id"))
    check("被驳回评论申诉提交成功", st == 200 and body.get("code") == 0 and bool(appeal_bad), body)
    st, body = call("POST", f"/community/admin/appeals/{appeal_bad}/review",
                    {"decision": "OVERTURN", "note": "撤销驳回，恢复评论"}, m2_tok)
    check("被驳回评论申诉撤销成功", st == 200 and body.get("code") == 0, body)
    _, _, recs, _ = notifications(commenter_tok)
    n1 = find_notif(recs, "COMMUNITY_APPEAL_RESULT", appeal_bad) or {}
    n2 = find_notif(recs, "COMMUNITY_COMMENT_RESTORED", c_bad_id) or {}
    check("评论申诉撤销 → 申诉结果与评论恢复通知",
          "撤销并恢复展示" in (n1.get("body") or "") and "撤销驳回，恢复评论" in (n1.get("body") or "")
          and n1.get("link") == f"/community/articles/{a_id}"
          and n2.get("title") == "评论已恢复展示" and "恢复公开展示" in (n2.get("body") or "")
          and n2.get("link") == f"/community/articles/{a_id}", (n1, n2))

    # ---------------- 4 举报结果：不受理 / 删除评论 / 下架文章 ----------------
    r_dis = create_report(rep1_tok, "ARTICLE", a_id, "ILLEGAL", "通知测试-不受理")
    _, _, author_before, _ = notifications(author_tok)
    st, body = call("POST", f"/community/admin/reports/{r_dis}/resolve",
                    {"decision": "DISMISS", "note": "举报不成立"}, m1_tok)
    check("举报不受理处理成功", st == 200 and body.get("code") == 0, body)
    _, _, recs, _ = notifications(rep1_tok)
    n = find_notif(recs, "COMMUNITY_REPORT_RESULT", r_dis) or {}
    check("举报不受理 → 举报人收到结果（不予受理+说明）",
          n.get("title") == "举报处理结果" and "不予受理" in (n.get("body") or "")
          and "举报不成立" in (n.get("body") or "") and n.get("link") == "/community/reports", n)
    _, _, author_after, _ = notifications(author_tok)
    check("不受理 → 被举报文章作者不收到新通知",
          len(author_after) == len(author_before)
          and find_notif(author_after, "COMMUNITY_REPORT_RESULT", r_dis) is None)

    c_rm = add_comment(commenter_tok, a_id, "这是之后被举报的评论")
    c_rm_id = str(c_rm.get("id"))
    check("用于举报测试的评论正常发布", c_rm.get("status") == "PUBLISHED", c_rm)
    r_one = create_report(rep1_tok, "COMMENT", c_rm_id, "PRIVACY", "隐私问题")
    r_two = create_report(rep2_tok, "COMMENT", c_rm_id, "FRAUD_AD", "广告问题")
    st, body = call("POST", f"/community/admin/reports/{r_one}/resolve",
                    {"decision": "REMOVE_COMMENT", "note": "评论违规"}, m1_tok)
    check("举报删除评论处理成功", st == 200 and body.get("code") == 0, body)
    _, _, recs1, _ = notifications(rep1_tok)
    n1 = find_notif(recs1, "COMMUNITY_REPORT_RESULT", r_one) or {}
    check("举报处理 → 主举报人收到删除评论结果",
          "已删除评论" in (n1.get("body") or "") and "评论违规" in (n1.get("body") or "")
          and n1.get("link") == "/community/reports", n1)
    _, _, recs2, _ = notifications(rep2_tok)
    n2 = find_notif(recs2, "COMMUNITY_REPORT_RESULT", r_two) or {}
    check("同目标其余举报自动关闭 → 另一举报人也收到结果通知",
          "已删除评论" in (n2.get("body") or "") and "同一内容已在举报" in (n2.get("body") or "")
          and n2.get("link") == "/community/reports", n2)
    _, _, crecs2, _ = notifications(commenter_tok)
    ncm = find_notif(crecs2, "COMMUNITY_COMMENT_REMOVED", c_rm_id) or {}
    check("评论被移除 → 评论作者收到原因/申诉提示/申诉页链接",
          ncm.get("title") == "评论已被移除" and f"《{a_title}》" in (ncm.get("body") or "")
          and "评论违规" in (ncm.get("body") or "") and "7 天" in (ncm.get("body") or "")
          and ncm.get("link") == "/community/reports", ncm)
    leak_text = json.dumps([n1, n2, ncm], ensure_ascii=False)
    check("处置结果通知不泄露操作人/举报人身份与密码",
          all(x not in leak_text for x in [m1_name, rep1_name, rep2_name, PASSWORD]),
          "sensitive identity leaked")

    f_id = publish_article(author_tok, m1_tok, f"通知测试文章F {STAMP}", "安全摘要", "安全的文章内容。")
    r_f = create_report(rep1_tok, "ARTICLE", f_id, "ILLEGAL", "文章举报")
    st, body = call("POST", f"/community/admin/reports/{r_f}/resolve",
                    {"decision": "TAKEDOWN_ARTICLE", "note": "文章违规下架"}, m1_tok)
    check("举报下架文章处理成功", st == 200 and body.get("code") == 0, body)
    _, _, recs, _ = notifications(rep1_tok)
    n = find_notif(recs, "COMMUNITY_REPORT_RESULT", r_f) or {}
    check("举报下架 → 举报人收到下架结果",
          "已下架文章" in (n.get("body") or "") and "文章违规下架" in (n.get("body") or ""), n)
    _, _, recs, _ = notifications(author_tok)
    n = find_notif(recs, "COMMUNITY_ARTICLE_TAKEDOWN", f_id) or {}
    check("举报下架 → 文章作者收到下架通知",
          "文章违规下架" in (n.get("body") or "") and "7 天" in (n.get("body") or "")
          and n.get("link") == f"/community/articles/{f_id}", n)

    # ---------------- 5 自删不通知 + 读取契约 ----------------
    c_self = add_comment(commenter_tok, a_id, "自己删除的评论")
    c_self_id = str(c_self.get("id"))
    check("自删测试评论正常发布", c_self.get("status") == "PUBLISHED", c_self)
    _, _, before, unread_before = notifications(commenter_tok)
    st, body = call("DELETE", f"/community/comments/{c_self_id}", token=commenter_tok)
    check("评论作者自删评论成功", st == 200 and body.get("code") == 0, body)
    _, _, after, unread_after = notifications(commenter_tok)
    check("评论作者自删不发通知（列表与未读数不变）",
          len(after) == len(before) and unread_after == unread_before,
          f"before={len(before)}/{unread_before} after={len(after)}/{unread_after}")

    st, body, recs, unread = notifications(author_tok)
    check("通知列表返回 link 与未读计数",
          st == 200 and body.get("code") == 0 and len(recs) >= 5 and unread >= 1
          and any(n.get("link") for n in recs), (unread, len(recs)))
    target = next((n for n in recs if not n.get("read")), None)
    check("存在未读通知可测试已读", target is not None)
    nid = (target or {}).get("notificationId")
    st, rd = call("POST", f"/notifications/{nid}/read", None, author_tok)
    check("单条已读返回未读数-1",
          st == 200 and rd.get("code") == 0 and rd.get("data") == unread - 1, rd)
    st, rd2 = call("POST", f"/notifications/{nid}/read", None, author_tok)
    check("重复标记已读不改未读数", st == 200 and rd2.get("data") == unread - 1, rd2)
    st, body = call("POST", f"/notifications/{nid}/read", None, commenter_tok)
    check("读取他人通知被 403/20003 拒绝", st == 403 and body.get("code") == 20003, body)
    _, _, urecs, ucount = notifications(author_tok, unread_only=True)
    check("只看未读：已读通知不在列表且未读数一致",
          all(not n.get("read") for n in urecs) and ucount == unread - 1
          and all(n.get("notificationId") != nid for n in urecs), (ucount, urecs[:2]))
    st, allbody = call("POST", "/notifications/read-all", None, author_tok)
    check("全部已读返回未读数 0",
          st == 200 and allbody.get("code") == 0 and allbody.get("data") == 0, allbody)
    _, _, recs2, unread2 = notifications(author_tok)
    check("全部已读后列表均为已读且未读=0",
          unread2 == 0 and recs2 and all(n.get("read") for n in recs2), unread2)
    _, _, _, uc = notifications(commenter_tok)
    check("他人未读数不受影响", uc > 0, uc)

    passed = sum(1 for _, ok, _ in RESULTS if ok)
    failed = [(n, d) for n, ok, d in RESULTS if not ok]
    print(f"\n共 {len(RESULTS)} 项检查：PASS {passed} / FAIL {len(failed)}")
    if failed:
        print("失败项：")
        for n, d in failed:
            print(f" - {n}: {d[:400]}")
    print(f"ARTIFACTS stamp={STAMP} article_a={a_id} comment={c_bad_id} report={r_f}")
    return 0 if not failed else 1


if __name__ == "__main__":
    raise SystemExit(main())
