"""S2-4 敏感内容辅助审核与人工复核的真实 API E2E。

前提：
- backend-java 以 test profile 指向独立空测试库 ai_travel_test 启动（默认 http://localhost:8091/api）；
  Flyway 已应用 V1..V12（含规则集/规则种子、扫描表、评论 status 与 origin=SCAN 约束）。
- 环境提供 MYSQL_USER / MYSQL_PASSWORD（及可选 MYSQL_HOST / MYSQL_PORT / MYSQL_EXE）。
- bootstrap 配置来自 .tools/s22-e2e-secrets.json；若库内尚无管理员则完成双人初始化。
- 脚本只允许指向 *_test 库；会用 SQL 切换规则集版本并核对扫描记录。
- 不打印密码、bootstrap token、JWT。

覆盖：v1 规则种子；文章提交扫描与仅审核员可见的辅助提示；手机号证据脱敏；安全文章仍须人工通过；
评论命中 HOLD 转待审（不公开/不计数）；FLAG-only 不拦截；待审队列与回避；人工通过/驳回；
驳回必填原因、处置记录/审核记录、申诉撤销恢复；并发复核仅一次；评论作者自删待审评论；
规则集 v2 切换后新规则生效、旧扫描保持 v1；审核记录筛选。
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

BASE = os.environ.get("SCREEN_BASE_URL", "http://localhost:8091/api").rstrip("/")
ROOT = pathlib.Path(__file__).resolve().parents[2]
SECRETS = json.loads((ROOT / ".tools" / "s22-e2e-secrets.json").read_text(encoding="utf-8-sig"))
PRIMARY = SECRETS["primaryUser"]
SECONDARY = SECRETS["secondaryUser"]
PRIMARY_TOKEN = SECRETS["primaryToken"]
SECONDARY_TOKEN = SECRETS["secondaryToken"]
PASSWORD = "GovTest12345"
STAMP = str(int(time.time()))[-8:]
SCHEMA = os.environ.get("SCREEN_TEST_SCHEMA", "ai_travel_test")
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


def main() -> int:
    print(f"S2-4 辅助筛查 E2E base={BASE} schema={SCHEMA} stamp={STAMP}")
    primary_tok, secondary_tok = setup_admins()
    check("primary 为 ADMIN", role_of(primary_tok) == "ADMIN", role_of(primary_tok))
    check("secondary 为 ADMIN", role_of(secondary_tok) == "ADMIN", role_of(secondary_tok))
    mod1_tok = grant_moderator(f"sc_m1_{STAMP}", primary_tok, secondary_tok)
    mod2_tok = grant_moderator(f"sc_m2_{STAMP}", primary_tok, secondary_tok)
    check("mod1/mod2 为 COMMUNITY_MODERATOR",
          role_of(mod1_tok) == "COMMUNITY_MODERATOR" and role_of(mod2_tok) == "COMMUNITY_MODERATOR")
    author_tok = ensure_user_login(f"sc_a_{STAMP}")
    commenter_tok = ensure_user_login(f"sc_c_{STAMP}")
    other_tok = ensure_user_login(f"sc_o_{STAMP}")
    check("普通用户角色为 USER", role_of(author_tok) == "USER")

    seed = sql("SELECT CONCAT((SELECT COUNT(*) FROM t_moderation_ruleset WHERE version='v1' AND status='ACTIVE'),"
               "'/',(SELECT COUNT(*) FROM t_moderation_rule WHERE ruleset_version='v1' AND enabled=1))")
    check("规则集 v1 为 ACTIVE 且 9 条启用规则已种子化", seed == "1/9", seed)

    # ---------------- 1 文章提交扫描与审核台提示 ----------------
    a_id = create_article(author_tok, f"筛选文章A {STAMP}", "加微信 travel_abc123 获取内部低价",
                          "# 行程\n联系 13800138000，100% 保证最低价，详见 https://example.com/route")
    submit_article(author_tok, a_id)
    st, q_body = call("GET", "/community/admin/articles?status=PENDING&size=50", token=mod1_tok)
    a_card = find((q_body.get("data") or {}).get("records") or [], a_id) or {}
    hits = a_card.get("moderationHits") or []
    codes = {h.get("code") for h in hits}
    check("文章提交后审核队列出现辅助提示（风险/版本/命中）",
          st == 200 and q_body.get("code") == 0 and a_card.get("moderationRiskLevel") == "HIGH"
          and a_card.get("moderationRuleVersion") == "v1"
          and {"CONTACT_PHONE", "ADD_WECHAT", "EXTERNAL_URL", "EXAGGERATED_CLAIM"}.issubset(codes), a_card)
    phone_hit = next((h for h in hits if h.get("code") == "CONTACT_PHONE"), {})
    check("手机号命中证据脱敏为前3+****+后2", phone_hit.get("evidence") == "138****00", phone_hit)
    check("命中明细包含规则版本 v1 与命中片段",
          all(h.get("ruleVersion") == "v1" for h in hits) and all(h.get("evidence") is not None for h in hits), hits[:2])
    st, pre = call("GET", f"/community/articles/{a_id}", token=other_tok)
    check("命中规则的文章提交后不会自动公开", pre.get("code") == 30301, pre)
    _, ad = get_article(author_tok, a_id)
    check("普通作者查看待审文章不返回辅助提示字段",
          "moderationHits" not in json.dumps(ad, ensure_ascii=False)
          and "moderationRiskLevel" not in json.dumps(ad, ensure_ascii=False)
          and "moderationRuleVersion" not in json.dumps(ad, ensure_ascii=False), ad)

    d_id = create_article(author_tok, f"安全文章D {STAMP}", "安全摘要", "安静的公园散步路线。")
    submit_article(author_tok, d_id)
    _, q_body_d = call("GET", "/community/admin/articles?status=PENDING&size=50", token=mod1_tok)
    d_card = find((q_body_d.get("data") or {}).get("records") or [], d_id) or {}
    check("安全文章不命中规则且仍待人工审核（不自动通过）",
          d_card.get("status") == "PENDING" and not (d_card.get("moderationHits") or []), d_card)
    approve_article(mod1_tok, a_id)
    approve_article(mod1_tok, d_id)
    _, pub = get_article(other_tok, a_id)
    check("命中规则的待审文章仍须人工判断，可通过后才公开",
          pub.get("status") == "PUBLISHED", pub)
    check("公开文章详情不泄露辅助提示字段",
          "moderationHits" not in json.dumps(pub, ensure_ascii=False)
          and "moderationRuleVersion" not in json.dumps(pub, ensure_ascii=False), pub)
    _, rev = get_article(mod1_tok, a_id)
    check("审核员查看已发布文章仍能看到最新辅助提示", bool(rev.get("moderationHits")), rev.keys())
    st, pub_list = call("GET", f"/community/articles?keyword={STAMP}&size=50", token=other_tok)
    check("公开列表不泄露辅助提示字段",
          "moderationHits" not in json.dumps(pub_list, ensure_ascii=False)
          and "moderationRuleVersion" not in json.dumps(pub_list, ensure_ascii=False), "leaked")

    # ---------------- 2 评论扫描：安全/待审/FLAG-only ----------------
    c_clean = add_comment(other_tok, a_id, "很实用的路线，谢谢分享。")
    check("安全评论直接发布（PUBLISHED）", c_clean.get("status") == "PUBLISHED", c_clean)
    _, ad = get_article(other_tok, a_id)
    check("安全评论计入 comment_count=1", ad.get("commentCount") == 1, ad)
    c_p1 = add_comment(commenter_tok, a_id, "联系我 13800138000 咨询")
    c_p1_id = str(c_p1.get("id"))
    check("命中手机号规则的评论转 PENDING", c_p1.get("status") == "PENDING", c_p1)
    _, ad = get_article(other_tok, a_id)
    check("待审评论不计入 comment_count（仍为 1）", ad.get("commentCount") == 1, ad)
    cdata = get_comments(other_tok, a_id)
    check("待审评论不出现在公开评论列表",
          find(cdata.get("records") or [], c_p1_id) is None
          and find(cdata.get("records") or [], c_clean.get("id")) is not None, cdata)
    c_p2 = add_comment(commenter_tok, a_id, "加微信 abcde12345 有优惠")
    c_p2_id = str(c_p2.get("id"))
    check("命中微信导流规则的评论转 PENDING", c_p2.get("status") == "PENDING", c_p2)
    c_flag = add_comment(other_tok, a_id, "100% 保证最低价")
    c_flag_id = str(c_flag.get("id"))
    check("仅命中 FLAG 规则的评论仍直接 PUBLISHED", c_flag.get("status") == "PUBLISHED", c_flag)
    row = sql(f"SELECT risk_level, hold, hit_count FROM t_moderation_scan WHERE target_type='COMMENT' "
              f"AND target_id={int(c_flag_id)} ORDER BY id DESC LIMIT 1").split("\t")
    check("FLAG 扫描记录：MEDIUM / hold=0 / 有命中",
          len(row) == 3 and row[0] == "MEDIUM" and row[1] == "0" and int(row[2]) >= 1, row)
    _, ad = get_article(other_tok, a_id)
    check("FLAG-only 评论计入 comment_count（=2）", ad.get("commentCount") == 2, ad)

    # ---------------- 3 待审队列与回避 ----------------
    st, q = pending_queue(mod1_tok)
    q_recs = (q.get("data") or {}).get("records") or []
    p1 = find(q_recs, c_p1_id) or {}
    p1_hits = p1.get("hits") or []
    p1_phone = next((h for h in p1_hits if h.get("code") == "CONTACT_PHONE"), {})
    check("待审队列包含评论内容/文章标题/作者/命中明细",
          st == 200 and q.get("code") == 0 and p1.get("content") == "联系我 13800138000 咨询"
          and (p1.get("articleTitle") or "").startswith("筛选文章A") and bool(p1.get("authorName"))
          and p1.get("riskLevel") == "HIGH" and p1.get("ruleVersion") == "v1"
          and p1_phone.get("ruleVersion") == "v1" and p1_phone.get("evidence") == "138****00", p1)
    check("待审队列：非涉事审核员可复核（canReview=true）", p1.get("canReview") is True, p1)
    check("待审队列不含已发布的引言/FLAG 评论",
          find(q_recs, c_clean.get("id")) is None and find(q_recs, c_flag_id) is None)
    st, body = pending_queue(author_tok)
    check("普通用户访问待审评论队列被 403/20003 拒绝", st == 403 and body.get("code") == 20003, body)
    st, body = call("POST", f"/community/admin/comments/{c_p1_id}/review", {"decision": "APPROVE"}, author_tok)
    check("普通用户复核评论被 403/20003 拒绝", st == 403 and body.get("code") == 20003, body)

    b_id = publish_article(mod2_tok, primary_tok, f"审核员本人文章B {STAMP}", "安全摘要", "审核员写的安全内容。")
    c_on_b = add_comment(other_tok, b_id, "加微信 on_b_abc123 私聊")
    c_on_b_id = str(c_on_b.get("id"))
    check("审核员文章 B 下评论命中导流规则转 PENDING", c_on_b.get("status") == "PENDING", c_on_b)
    c_mod2 = add_comment(mod2_tok, a_id, "联系 13900139000 咨询")
    c_mod2_id = str(c_mod2.get("id"))
    check("审核员 mod2 自己的评论命中手机号规则转 PENDING", c_mod2.get("status") == "PENDING", c_mod2)
    _, q2 = pending_queue(mod2_tok, 100)
    q2_recs = (q2.get("data") or {}).get("records") or []
    qm2 = find(q2_recs, c_mod2_id) or {}
    qb = find(q2_recs, c_on_b_id) or {}
    check("评论作者兼审核员：队列提示回避且不可复核",
          qm2.get("canReview") is False and bool(qm2.get("reviewBlockedReason")), qm2)
    check("文章作者兼审核员：本人文章下评论提示回避",
          qb.get("canReview") is False and bool(qb.get("reviewBlockedReason")), qb)
    st, body = call("POST", f"/community/admin/comments/{c_mod2_id}/review",
                    {"decision": "APPROVE"}, mod2_tok)
    check("审核员复核自己的评论被 403/30313 拒绝", st == 403 and body.get("code") == 30313, body)
    st, body = call("POST", f"/community/admin/comments/{c_on_b_id}/review",
                    {"decision": "REJECT", "note": "不该成功"}, mod2_tok)
    check("审核员复核本人文章下的评论被 403/30313 拒绝", st == 403 and body.get("code") == 30313, body)
    st, body = call("POST", f"/community/admin/comments/{c_mod2_id}/review",
                    {"decision": "APPROVE", "note": "本人评论由其他审核员处理"}, mod1_tok)
    check("其他审核员可通过 mod2 的待审评论",
          st == 200 and body.get("code") == 0 and (body.get("data") or {}).get("status") == "PUBLISHED", body)
    st, body = call("POST", f"/community/admin/comments/{c_on_b_id}/review",
                    {"decision": "APPROVE"}, mod1_tok)
    check("其他审核员可通过审核员文章下的待审评论",
          st == 200 and body.get("code") == 0 and (body.get("data") or {}).get("status") == "PUBLISHED", body)
    c_b_data = get_comments(other_tok, b_id)
    check("通过后评论出现在文章 B 公开评论列表",
          find(c_b_data.get("records") or [], c_on_b_id) is not None, c_b_data)

    # ---------------- 4 人工通过 / 驳回 ----------------
    _, ad = get_article(other_tok, a_id)
    before_approve = ad.get("commentCount")
    st, body = call("POST", f"/community/admin/comments/{c_p1_id}/review",
                    {"decision": "APPROVE", "note": "内容正常"}, mod1_tok)
    ok_data = body.get("data") or {}
    check("人工通过待审评论 -> PUBLISHED",
          st == 200 and body.get("code") == 0 and ok_data.get("status") == "PUBLISHED"
          and not ok_data.get("rejectReason"), body)
    _, ad = get_article(other_tok, a_id)
    check("通过后评论计入 comment_count 且仅 +1",
          ad.get("commentCount") == before_approve + 1, f"{before_approve} -> {ad.get('commentCount')}")
    cdata = get_comments(other_tok, a_id)
    check("通过后评论出现在公开评论列表", find(cdata.get("records") or [], c_p1_id) is not None, cdata)
    st, body = call("POST", f"/community/admin/comments/{c_p1_id}/review", {"decision": "APPROVE"}, mod1_tok)
    check("重复复核已通过评论被 409/30314 拒绝", st == 409 and body.get("code") == 30314, body)
    _, el = call("GET", "/community/me/appeals/eligible", token=commenter_tok)
    check("通过的评论不产生可申诉处置",
          all(not (a.get("targetType") == "COMMENT" and str(a.get("targetId")) == c_p1_id)
              for a in (el.get("data") or [])), el)

    _, ad = get_article(other_tok, a_id)
    before_reject = ad.get("commentCount")
    st, body = call("POST", f"/community/admin/comments/{c_p2_id}/review",
                    {"decision": "REJECT", "note": "   "}, mod1_tok)
    check("驳回待审评论未填原因返回 10001", body.get("code") == 10001, body)
    st, body = call("POST", f"/community/admin/comments/{c_p2_id}/review",
                    {"decision": "REJECT", "note": "广告导流"}, mod1_tok)
    rej_data = body.get("data") or {}
    check("人工驳回待审评论 -> REJECTED 且保留原因",
          st == 200 and body.get("code") == 0 and rej_data.get("status") == "REJECTED"
          and rej_data.get("rejectReason") == "广告导流", body)
    _, ad = get_article(other_tok, a_id)
    check("驳回待审评论不改变 comment_count", ad.get("commentCount") == before_reject, ad)
    cdata = get_comments(other_tok, a_id)
    check("被驳回评论不出现在公开评论列表", find(cdata.get("records") or [], c_p2_id) is None, cdata)
    _, q3 = pending_queue(mod1_tok, 100)
    check("被驳回评论已离开待审队列",
          find((q3.get("data") or {}).get("records") or [], c_p2_id) is None)
    st, audit = call("GET", "/community/admin/moderation-audit?page=1&size=100&action=COMMENT_REMOVE", token=mod1_tok)
    audit_recs = (audit.get("data") or {}).get("records") or []
    rec = next((r for r in audit_recs if str(r.get("targetId")) == c_p2_id), {})
    check("驳回写 COMMENT_REMOVE 审核记录（PENDING→REMOVED，origin=SCAN，v1）",
          rec.get("beforeStatus") == "PENDING" and rec.get("afterStatus") == "REMOVED"
          and "origin=SCAN" in (rec.get("detail") or "")
          and "rulesetVersion=v1" in (rec.get("detail") or ""), rec)

    # ---------------- 5 被驳回评论的申诉撤销恢复 ----------------
    _, el = call("GET", "/community/me/appeals/eligible", token=commenter_tok)
    p2_action = next((a for a in (el.get("data") or [])
                      if a.get("targetType") == "COMMENT" and str(a.get("targetId")) == c_p2_id), None)
    check("被驳回评论作者可申诉（COMMENT_REMOVE，原因保留）",
          p2_action is not None and p2_action.get("actionType") == "COMMENT_REMOVE"
          and p2_action.get("reason") == "广告导流", el)
    p2_action_id = str((p2_action or {}).get("id"))
    st, body = call("POST", "/community/appeals", {"actionId": p2_action_id, "reason": "请求恢复评论"},
                    commenter_tok)
    appeal_id = str((body.get("data") or {}).get("id"))
    check("被驳回评论作者提交申诉成功", st == 200 and body.get("code") == 0 and bool(appeal_id), body)
    st, body = call("POST", "/community/appeals", {"actionId": p2_action_id, "reason": "重复申诉"},
                    commenter_tok)
    check("同一驳回处置重复申诉被 409/30312 拒绝", st == 409 and body.get("code") == 30312, body)
    st, body = call("POST", f"/community/admin/appeals/{appeal_id}/review",
                    {"decision": "OVERTURN", "note": "原处置人不能复核"}, mod1_tok)
    check("原处置人复核该申诉被 403/30313 拒绝", st == 403 and body.get("code") == 30313, body)
    st, all_ap = call("GET", "/community/admin/appeals?page=1&size=50&status=ALL", token=mod2_tok)
    ap2 = find((all_ap.get("data") or {}).get("records") or [], appeal_id) or {}
    check("其他审核员视角可复核申诉", ap2.get("canReview") is True, ap2)
    st, body = call("POST", f"/community/admin/appeals/{appeal_id}/review",
                    {"decision": "OVERTURN", "note": "撤销驳回，恢复评论"}, mod2_tok)
    check("申诉复核撤销 -> OVERTURNED",
          st == 200 and body.get("code") == 0 and (body.get("data") or {}).get("status") == "OVERTURNED", body)
    _, ad = get_article(other_tok, a_id)
    check("申诉撤销后评论重新公开并计入 comment_count",
          ad.get("commentCount") == before_reject + 1, f"{before_reject} -> {ad.get('commentCount')}")
    cdata = get_comments(other_tok, a_id)
    check("恢复后的评论出现在公开评论列表", find(cdata.get("records") or [], c_p2_id) is not None, cdata)
    _, el = call("GET", "/community/me/appeals/eligible", token=commenter_tok)
    check("恢复后该处置不再可申诉",
          all(not (a.get("targetType") == "COMMENT" and str(a.get("targetId")) == c_p2_id)
              for a in (el.get("data") or [])))
    st, audit_restore = call("GET", "/community/admin/moderation-audit?page=1&size=100&action=COMMENT_RESTORE",
                             token=mod1_tok)
    restore_recs = (audit_restore.get("data") or {}).get("records") or []
    restore = next((r for r in restore_recs if str(r.get("targetId")) == c_p2_id), {})
    check("恢复写 COMMENT_RESTORE（REMOVED→PUBLISHED）",
          restore.get("beforeStatus") == "REMOVED" and restore.get("afterStatus") == "PUBLISHED", restore)

    # ---------------- 6 评论作者自删待审评论 ----------------
    c_self = add_comment(other_tok, a_id, "加微信 selfdel_abc123")
    c_self_id = str(c_self.get("id"))
    _, ad = get_article(other_tok, a_id)
    before_self = ad.get("commentCount")
    st, body = call("DELETE", f"/community/comments/{c_self_id}", token=other_tok)
    check("评论作者可撤回自己的待审评论", st == 200 and body.get("code") == 0, body)
    _, ad = get_article(other_tok, a_id)
    check("撤回待审评论不改变 comment_count", ad.get("commentCount") == before_self, ad)
    _, q4 = pending_queue(mod1_tok, 100)
    check("撤回的待审评论离开队列", find((q4.get("data") or {}).get("records") or [], c_self_id) is None)
    _, el = call("GET", "/community/me/appeals/eligible", token=other_tok)
    check("自删待审评论不生成可申诉处置",
          all(not (a.get("targetType") == "COMMENT" and str(a.get("targetId")) == c_self_id)
              for a in (el.get("data") or [])))

    # ---------------- 7 并发人工通过同一待审评论 ----------------
    c_conc = add_comment(other_tok, a_id, "加微信 conc_abc123 咨询")
    c_conc_id = str(c_conc.get("id"))
    _, ad = get_article(other_tok, a_id)
    before_conc = ad.get("commentCount")
    barrier = threading.Barrier(2)

    def approve_conc(actor_tok):
        barrier.wait()
        return call("POST", f"/community/admin/comments/{c_conc_id}/review",
                    {"decision": "APPROVE"}, actor_tok)

    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
        c_res = list(ex.map(approve_conc, [mod1_tok, primary_tok]))
    check("并发通过同一待审评论仅一个成功，另一个 409/30314",
          sum(1 for s, b in c_res if s == 200 and b.get("code") == 0) == 1
          and sorted(s for s, _ in c_res) == [200, 409]
          and all(b.get("code") == 30314 for s, b in c_res if s == 409),
          [(s, b.get("code")) for s, b in c_res])
    _, ad = get_article(other_tok, a_id)
    check("并发通过评论计数只增加 1", ad.get("commentCount") == before_conc + 1,
          f"{before_conc} -> {ad.get('commentCount')}")

    # ---------------- 8 规则集版本切换 v1 -> v2 ----------------
    sql("INSERT INTO t_moderation_ruleset (version, status, note, activated_at) " +
        "VALUES ('v2', 'ACTIVE', 'E2E v2 规则集', NOW()); ")
    sql("UPDATE t_moderation_ruleset SET status = 'ARCHIVED' WHERE version = 'v1'")
    sql("INSERT INTO t_moderation_rule (id, ruleset_version, code, name, category, severity, action_hint, " +
        "pattern_type, pattern, case_insensitive, description, enabled) VALUES " +
        "(9001, 'v2', 'S24_V2_TEST', '仅V2测试规则', 'TEST', 'HIGH', 'HOLD', 'KEYWORD', '触发器测试词', 0, 'E2E', 1)")
    c_v2 = add_comment(other_tok, a_id, "包含 触发器测试词 的评论")
    c_v2_id = str(c_v2.get("id"))
    check("规则集 v2 生效：新规则命中使评论转 PENDING", c_v2.get("status") == "PENDING", c_v2)
    _, q5 = pending_queue(mod1_tok, 100)
    q5_recs = (q5.get("data") or {}).get("records") or []
    v2_item = find(q5_recs, c_v2_id) or {}
    v2_hits = v2_item.get("hits") or []
    check("待审队列显示规则版本 v2 与 v2 命中明细",
          v2_item.get("ruleVersion") == "v2"
          and any(h.get("code") == "S24_V2_TEST" and h.get("ruleVersion") == "v2" for h in v2_hits), v2_item)
    old_ver = sql(f"SELECT ruleset_version FROM t_moderation_scan WHERE target_type='COMMENT' "
                  f"AND target_id={int(c_p1_id)} ORDER BY id DESC LIMIT 1")
    check("历史扫描记录保持 v1 版本不变", old_ver == "v1", old_ver)
    c_phone_v2 = add_comment(other_tok, a_id, "13900139000")
    check("v2 激活后 v1 规则不再生效（手机号评论直接发布）",
          c_phone_v2.get("status") == "PUBLISHED", c_phone_v2)
    new_scan_ver = sql(f"SELECT ruleset_version FROM t_moderation_scan WHERE target_type='COMMENT' "
                       f"AND target_id={int(c_phone_v2.get('id'))} ORDER BY id DESC LIMIT 1")
    check("新评论扫描记录使用 v2 版本", new_scan_ver == "v2", new_scan_ver)

    # ---------------- 9 审核记录筛选与计数 ----------------
    st, audit_approve = call("GET", "/community/admin/moderation-audit?page=1&size=100&action=COMMENT_APPROVE",
                             token=mod1_tok)
    approve_recs = (audit_approve.get("data") or {}).get("records") or []
    check("审核记录可按 COMMENT_APPROVE 筛选且记录非空",
          st == 200 and len(approve_recs) >= 2 and all(r.get("action") == "COMMENT_APPROVE" for r in approve_recs),
          audit_approve)
    check("COMMENT_APPROVE 记录为 PENDING→PUBLISHED 且含规则版本",
          all(r.get("beforeStatus") == "PENDING" and r.get("afterStatus") == "PUBLISHED"
              and "rulesetVersion=" in (r.get("detail") or "") for r in approve_recs[:3]),
          approve_recs[:2])
    check("审核记录响应不含密码与 bootstrap token",
          all(x not in json.dumps(audit_approve, ensure_ascii=False)
              for x in [PASSWORD, PRIMARY_TOKEN, SECONDARY_TOKEN]), "sensitive value leaked")

    passed = sum(1 for _, ok, _ in RESULTS if ok)
    failed = [(n, d) for n, ok, d in RESULTS if not ok]
    print(f"\n共 {len(RESULTS)} 项检查：PASS {passed} / FAIL {len(failed)}")
    if failed:
        print("失败项：")
        for n, d in failed:
            print(f" - {n}: {d[:400]}")
    print(f"ARTIFACTS stamp={STAMP} article_a={a_id} comment_pending={c_p1_id} comment_rejected={c_p2_id}")
    return 0 if not failed else 1


if __name__ == "__main__":
    raise SystemExit(main())

