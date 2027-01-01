"""S4-1 账号注销、数据导出与删除重放的真实 API E2E。

前提：backend-java 以 test profile 指向独立空测试库 ai_travel_test（默认 http://localhost:8091/api），
V1..V14 已应用；bootstrap 配置来自 .tools/s22-e2e-secrets.json；实例需配置
PRIVACY_LEDGER_FILE 与 PRIVACY_EXPORT_DIR 指向脚本读取的测试路径。只允许 *_test 库。

覆盖：导出二次验证、ZIP 内容与隐私排除、一次性下载/过期/伪造、导出清理；注销 7 天冷静期申请、
立即禁用与内容隐藏、评论计数、撤回恢复；到期清理与匿名化、个人数据清零、独立台账事件；
同名重新注册为新账号；删除前备份恢复后按台账重放、幂等、按 userId 不误伤同名新账号；
非管理员重放拒绝；隐私审计只追加触发器。"""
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

BASE = os.environ.get("PRIVACY_BASE_URL", "http://localhost:8091/api").rstrip("/")
ROOT = pathlib.Path(__file__).resolve().parents[2]
SECRETS = json.loads((ROOT / ".tools" / "s22-e2e-secrets.json").read_text(encoding="utf-8-sig"))
PRIMARY = SECRETS["primaryUser"]
SECONDARY = SECRETS["secondaryUser"]
PRIMARY_TOKEN = SECRETS["primaryToken"]
SECONDARY_TOKEN = SECRETS["secondaryToken"]
PASSWORD = "GovTest12345"
STAMP = str(int(time.time()))[-8:]
SCHEMA = os.environ.get("PRIVACY_TEST_SCHEMA", "ai_travel_test")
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
         "-u", env.get("MYSQL_USER", "ai_travel"), "-D", SCHEMA, "--default-character-set=utf8mb4", "-N", "-B", "-e", query],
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




import datetime
import io
import urllib.parse
import zipfile


ORIGIN = BASE[:-4] if BASE.endswith("/api") else BASE
LEDGER = pathlib.Path(os.environ.get("PRIVACY_TEST_LEDGER", str(ROOT / ".tools" / "privacy-test-ledger.jsonl")))
EXPORT_DIR = pathlib.Path(os.environ.get("PRIVACY_TEST_EXPORT_DIR", str(ROOT / ".tools" / "privacy-test-exports")))


def sql_fail(query: str) -> str:
    try:
        sql(query)
        return ""
    except RuntimeError as e:
        return str(e)


def raw_get(path: str, timeout: int = 60):
    req = urllib.request.Request(ORIGIN + path, method="GET")
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    try:
        with opener.open(req, timeout=timeout) as resp:
            return resp.status, resp.read(), dict(resp.headers)
    except urllib.error.HTTPError as e:
        return e.code, e.read(), dict(e.headers)


def header(headers: dict, name: str) -> str:
    for k, v in headers.items():
        if k.lower() == name.lower():
            return v
    return ""


def ledger_entries():
    if not LEDGER.exists():
        return []
    entries = []
    for line in LEDGER.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line:
            continue
        try:
            entries.append(json.loads(line))
        except Exception:
            entries.append({"event": "BAD_LINE", "raw": line[:100]})
    return entries


def ledger_events(user_id, event: str):
    return [e for e in ledger_entries()
            if e.get("event") == event and str(e.get("userId")) == str(user_id)]


def audit_count(user_id, action: str, result: str | None = None) -> int:
    extra = f" AND result='{result}'" if result else ""
    return int(sql(f"SELECT COUNT(*) FROM t_privacy_audit_log WHERE user_id={user_id} AND action='{action}'{extra}") or "0")


def parse_dt(value) -> datetime.datetime:
    return datetime.datetime.fromisoformat(str(value).replace("Z", ""))


def wait_request_status(request_id, status: str = "COMPLETED", timeout: int = 35) -> bool:
    deadline = time.time() + timeout
    while time.time() < deadline:
        if sql(f"SELECT status FROM t_account_deletion_request WHERE id={request_id}") == status:
            return True
        time.sleep(0.7)
    return False


def wait_count_zero(table: str, where: str, timeout: int = 25) -> bool:
    deadline = time.time() + timeout
    while time.time() < deadline:
        if sql(f"SELECT COUNT(*) FROM {table} WHERE {where}") == "0":
            return True
        time.sleep(0.7)
    return False


def me(token: str) -> dict:
    _, body = call("GET", "/auth/me", token=token)
    return body.get("data") or {}


def frozen(username: str) -> str:
    st, body = call("POST", "/auth/login", {"username": username, "password": PASSWORD})
    return f"http={st} code={body.get('code')} msg={str(body.get('message'))[:60]}"


def login_ok(username: str, password: str = PASSWORD) -> str:
    st, body = call("POST", "/auth/login", {"username": username, "password": password})
    if not (st == 200 and body.get("code") == 0):
        return ""
    return (body.get("data") or {}).get("accessToken") or ""


def comment_texts(token: str, article_id: str) -> list[str]:
    data = get_comments(token, article_id)
    return [str(c.get("content")) for c in (data.get("records") or [])]


def main() -> int:
    print(f"S4-1 隐私 E2E base={BASE} schema={SCHEMA} stamp={STAMP} ledger={LEDGER} exports={EXPORT_DIR}")
    primary_tok, secondary_tok = setup_admins()
    m1_name = f"pv_m1_{STAMP}"
    m1_tok = grant_moderator(m1_name, primary_tok, secondary_tok)
    c_name, a_name, b_name, d_name = (f"pv_c_{STAMP}", f"pv_a_{STAMP}", f"pv_b_{STAMP}", f"pv_d_{STAMP}")
    c_tok = ensure_user_login(c_name)
    a_tok = ensure_user_login(a_name)
    b_tok = ensure_user_login(b_name)
    d_tok = ensure_user_login(d_name)
    c_id, a_id, b_id, d_id = (str(me(t).get("id")) for t in (c_tok, a_tok, b_tok, d_tok))
    primary_id = str(me(primary_tok).get("id"))
    m1_id = str(me(m1_tok).get("id"))
    check("测试角色就绪（1 审核员 + 4 普通用户）",
          role_of(m1_tok) == "COMMUNITY_MODERATOR"
          and all(role_of(t) == "USER" for t in (c_tok, a_tok, b_tok, d_tok))
          and all(x not in ("None", "") for x in (c_id, a_id, b_id, d_id)),
          (c_id, a_id, b_id, d_id))
    st, body = call("POST", "/account/deletion", {"password": PASSWORD}, primary_tok)
    check("ADMIN 自助注销 → 403/20003，账号与角色不变",
          st == 403 and body.get("code") == 20003 and role_of(primary_tok) == "ADMIN", (st, body))
    st, body = call("POST", "/account/deletion", {"password": PASSWORD}, m1_tok)
    check("审核员自助注销 → 403/20003，角色不变",
          st == 403 and body.get("code") == 20003 and role_of(m1_tok) == "COMMUNITY_MODERATOR", (st, body))
    check("ADMIN/MODERATOR 注销被拒写 FAIL 隐私审计，且未创建注销请求",
          audit_count(primary_id, "DELETE_REQUEST", "FAIL") >= 1
          and audit_count(m1_id, "DELETE_REQUEST", "FAIL") >= 1
          and sql(f"SELECT COUNT(*) FROM t_account_deletion_request WHERE user_id IN ({primary_id},{m1_id})") == "0",
          (audit_count(primary_id, "DELETE_REQUEST", "FAIL"), audit_count(m1_id, "DELETE_REQUEST", "FAIL")))

    # ---------------- 1. 内容与导出夹具 ----------------
    s_title = f"Privacy S {STAMP}"
    s_content = f"S-CONTENT-{STAMP}-park-route"
    b_title = f"Privacy B {STAMP}"
    b_content = f"B-CONTENT-{STAMP}-private-article"
    a_title = f"Privacy A {STAMP}"
    a_content = f"A-CONTENT-{STAMP}-private-article"
    c_comment_text = f"C-OWN-COMMENT-{STAMP}"
    a_comment_text = f"A-OTHER-COMMENT-{STAMP}"
    s_id = publish_article(c_tok, m1_tok, s_title, "S summary", s_content)
    b_article_id = publish_article(b_tok, m1_tok, b_title, "B summary", b_content)
    a_article_id = publish_article(a_tok, m1_tok, a_title, "A summary", a_content)
    c_comment = add_comment(c_tok, s_id, c_comment_text)
    a_comment = add_comment(a_tok, s_id, a_comment_text)
    c_comment_id, a_comment_id = str(c_comment["id"]), str(a_comment["id"])
    _, like_body = call("POST", f"/community/articles/{b_article_id}/like", token=c_tok)
    _, fav_body = call("POST", f"/community/articles/{b_article_id}/favorite", token=c_tok)
    _, a_like_body = call("POST", f"/community/articles/{s_id}/like", token=a_tok)
    check("内容夹具就绪：C 文章/评论，B 文章，A 文章/评论/点赞",
          like_body.get("code") == 0 and fav_body.get("code") == 0 and a_like_body.get("code") == 0
          and sql(f"SELECT comment_count FROM t_community_article WHERE id={s_id}") == "2",
          (like_body, fav_body, a_like_body))

    fid = 900000000000000000 + int(STAMP[-5:]) * 100
    plan_id, day_id = fid + 1, fid + 2
    session_id, msg_id = fid + 3, fid + 4
    ai_log_id, notif_id = fid + 5, fid + 6
    plan_title = f"C-PLAN-{STAMP}"
    day_city = f"C-CITY-{STAMP}"
    chat_title = f"C-CHAT-{STAMP}"
    chat_marker = f"C-CHAT-MSG-{STAMP}"
    notif_marker = f"C-NOTIF-{STAMP}"
    sql(f"INSERT INTO t_travel_plan (id,user_id,title,status,destination,days) VALUES ({plan_id},{c_id},'{plan_title}','CONFIRMED','Chengdu',1)")
    sql(f"INSERT INTO t_travel_day (id,plan_id,day_index,city) VALUES ({day_id},{plan_id},1,'{day_city}')")
    sql(f"INSERT INTO t_chat_session (id,user_id,title) VALUES ({session_id},{c_id},'{chat_title}')")
    sql(f"INSERT INTO t_chat_message (id,session_id,user_id,role,content) VALUES ({msg_id},{session_id},{c_id},'user','{chat_marker}')")
    sql(f"INSERT INTO t_ai_generation_log (id,plan_id,user_id,trace_id,provider,model,raw_response) VALUES ({ai_log_id},{plan_id},{c_id},'pv-trace','test','test','AI-RAW-SECRET-MARKER-{STAMP}')")
    sql(f"INSERT INTO t_notification (id,user_id,type,title,body) VALUES ({notif_id},{c_id},'PRIVACY_TEST','Export notice','{notif_marker}')")
    b_plan_id = fid + 11
    b_chat_id = fid + 12
    sql(f"INSERT INTO t_travel_plan (id,user_id,title,status) VALUES ({b_plan_id},{b_id},'B-PLAN-SECRET-{STAMP}','DRAFT')")
    sql(f"INSERT INTO t_chat_session (id,user_id,title) VALUES ({b_chat_id},{b_id},'B-CHAT-SECRET-{STAMP}')")

    # ---------------- 2. 数据导出与一次性下载 ----------------
    st, body = call("POST", "/account/export", {"password": "WrongPass123"}, c_tok)
    check("导出申请密码错误 → 403/30505", st == 403 and body.get("code") == 30505, (st, body))
    check("导出密码错误同样落 FAIL 隐私审计", audit_count(c_id, "EXPORT_REQUEST", "FAIL") >= 1,
          audit_count(c_id, "EXPORT_REQUEST", "FAIL"))
    st, body = call("POST", "/account/export", {"password": PASSWORD}, c_tok)
    ticket = must("导出申请成功", st, body, lambda d: bool(d.get("downloadUrl")) and bool(d.get("fileName")))
    download_url = str(ticket["downloadUrl"])
    raw_token = download_url.split("token=", 1)[1] if "token=" in download_url else ""
    check("导出票据：ZIP 文件名/大小/24h 有效期/一次性链接",
          str(ticket.get("fileName")).endswith(".zip") and int(ticket.get("size") or 0) > 500
          and bool(ticket.get("expiresAt")) and download_url.startswith("/api/account/export/download?token=")
          and len(raw_token) >= 40, ticket)
    row = sql(f"SELECT file_path, IFNULL(used_at,'NULL'), token_hash FROM t_account_export_request WHERE user_id={c_id} ORDER BY id DESC LIMIT 1")
    fpath, used_at, token_hash = (row.split("\t") + ["", "", ""])[:3]
    file_path = pathlib.Path(fpath)
    check("库中仅存 token 哈希，导出文件生成且未使用",
          len(token_hash) == 64 and token_hash != raw_token and used_at == "NULL" and file_path.exists()
          and file_path.stat().st_size == int(ticket.get("size") or -1),
          (fpath, used_at, len(token_hash)))
    dl_path = download_url[4:] if download_url.startswith("/api") else download_url
    st, raw, headers = raw_get(download_url)
    check("一次性下载成功，ZIP 响应头正确",
          st == 200 and len(raw) == int(ticket.get("size") or -1)
          and header(headers, "Content-Type").startswith("application/zip")
          and "attachment" in header(headers, "Content-Disposition").lower()
          and "no-store" in header(headers, "Cache-Control").lower(),
          (st, len(raw), headers.get("Content-Type")))
    names, joined, zdata = [], "", {}
    try:
        with zipfile.ZipFile(io.BytesIO(raw)) as zf:
            names = zf.namelist()
            zdata = {n: zf.read(n) for n in names}
            joined = "\n".join(zdata[n].decode("utf-8", "replace") for n in names)
        zip_error = ""
    except Exception as e:  # noqa: BLE001
        zip_error = str(e)
    required = ["README.txt", "account.json", "plans.json", "chats.json", "community.json",
                "notifications.json", f"articles/{s_id}.md"]
    check("ZIP 含 README/账号/计划/聊天/社区/通知与本人文章 Markdown",
          not zip_error and all(n in names for n in required), (zip_error, names))
    try:
        account = json.loads(zdata["account.json"].decode("utf-8"))
        plans = json.loads(zdata["plans.json"].decode("utf-8"))
        chats = json.loads(zdata["chats.json"].decode("utf-8"))
        community = json.loads(zdata["community.json"].decode("utf-8"))
        notifs = json.loads(zdata["notifications.json"].decode("utf-8"))
        parse_error = ""
    except Exception as e:  # noqa: BLE001
        account, plans, chats, community, notifs = [], {}, {}, {}, {}
        parse_error = str(e)
    check("account.json 为本人资料且无密码/令牌字段",
          not parse_error and isinstance(account, list) and len(account) == 1
          and account[0].get("username") == c_name
          and account[0].get("id") is not None and str(account[0].get("id")) == c_id
          and not any("password" in k.lower() or "token" in k.lower() for k in account[0].keys()),
          (parse_error, account))
    plan_titles = [str(p.get("title")) for p in (plans.get("plans") or [])]
    day_cities = [str(x.get("city")) for x in (plans.get("days") or [])]
    msg_contents = [str(m.get("content")) for m in (chats.get("messages") or [])]
    session_titles = [str(x.get("title")) for x in (chats.get("sessions") or [])]
    articles = community.get("articles") or []
    comments = community.get("comments") or []
    likes = community.get("likes") or []
    favs = community.get("favorites") or []
    notif_bodies = [str(n.get("body")) for n in notifs]
    check("导出仅含本人计划/聊天/通知与本人文章评论点赞收藏",
          plan_title in plan_titles and day_city in day_cities and chat_title in session_titles
          and chat_marker in msg_contents and notif_marker in notif_bodies
          and any(str(x.get("id")) == s_id for x in articles)
          and any(str(x.get("content")) == c_comment_text for x in comments)
          and any(str(x.get("article_id")) == b_article_id for x in likes)
          and any(str(x.get("article_id")) == b_article_id for x in favs)
          and s_content in zdata.get(f"articles/{s_id}.md", b"").decode("utf-8", "replace"),
          (plan_titles, day_cities, session_titles, [x.get("id") for x in articles]))
    forbidden = ["password_hash", "token_hash", raw_token, PASSWORD, a_comment_text, a_name, b_name, d_name,
                 b_title, f"B-PLAN-SECRET-{STAMP}", f"AI-RAW-SECRET-MARKER-{STAMP}"]
    leaked = [x for x in forbidden if x and x in joined]
    check("导出严格排除他人资料/评论、AI 原始日志、密码哈希与下载 token",
          not leaked and a_comment_text not in joined and b_content not in joined, leaked)
    check("下载即作废：文件已删除、used_at 记录",
          not file_path.exists()
          and sql(f"SELECT IFNULL(used_at,'NULL') FROM t_account_export_request WHERE token_hash='{token_hash}'") != "NULL")
    st2, body2 = call("GET", dl_path)
    check("同一一次性链接第二次下载 → 410/30504", st2 == 410 and body2.get("code") == 30504, (st2, body2))
    check("已用下载链接的失败尝试落 FAIL 隐私审计", audit_count(c_id, "EXPORT_DOWNLOAD", "FAIL") >= 1,
          audit_count(c_id, "EXPORT_DOWNLOAD", "FAIL"))
    st3, body3 = call("GET", "/account/export/download?token=forged-token-value")
    st4, body4 = call("GET", "/account/export/download")
    check("伪造或缺省 token → 410/30504",
          st3 == 410 and body3.get("code") == 30504 and st4 == 410 and body4.get("code") == 30504,
          ((st3, body3.get("code")), (st4, body4.get("code"))))
    check("隐私审计记录导出申请与下载（OK）",
          audit_count(c_id, "EXPORT_REQUEST", "OK") >= 1 and audit_count(c_id, "EXPORT_DOWNLOAD", "OK") >= 1,
          (audit_count(c_id, "EXPORT_REQUEST"), audit_count(c_id, "EXPORT_DOWNLOAD")))

    # 过期导出：短 TTL 通过 SQL 过期后下载 410，并等待导出清理删除记录/文件
    time.sleep(1.1)
    st, body = call("POST", "/account/export", {"password": PASSWORD}, c_tok)
    ticket2 = must("再生成一次性导出以验证过期", st, body, lambda d: bool(d.get("downloadUrl")))
    exp_id = sql(f"SELECT id FROM t_account_export_request WHERE user_id={c_id} AND used_at IS NULL ORDER BY id DESC LIMIT 1")
    exp_row = sql(f"SELECT file_path FROM t_account_export_request WHERE id={exp_id}")
    exp_path = pathlib.Path(exp_row)
    sql(f"UPDATE t_account_export_request SET expires_at=DATE_SUB(NOW(), INTERVAL 1 MINUTE) WHERE id={exp_id}")
    exp_dl = str(ticket2["downloadUrl"])
    exp_dl = exp_dl[4:] if exp_dl.startswith("/api") else exp_dl
    st5, body5 = call("GET", exp_dl)
    check("过期下载链接 → 410/30504", st5 == 410 and body5.get("code") == 30504, (st5, body5))
    check("过期下载链接的失败尝试落 FAIL 隐私审计", audit_count(c_id, "EXPORT_DOWNLOAD", "FAIL") >= 2,
          audit_count(c_id, "EXPORT_DOWNLOAD", "FAIL"))
    swept = wait_count_zero("t_account_export_request", f"id={exp_id}", 20)
    check("过期导出记录与文件被定时清理", swept and not exp_path.exists(), (swept, str(exp_path)))

    # ---------------- 3. 注销申请、立即下架与撤回 ----------------
    st, body = call("POST", "/account/deletion", {"password": "WrongPass123"}, a_tok)
    check("注销申请密码错误 → 403/30505", st == 403 and body.get("code") == 30505, (st, body))
    check("注销密码错误同样落 FAIL 隐私审计", audit_count(a_id, "DELETE_REQUEST", "FAIL") >= 1,
          audit_count(a_id, "DELETE_REQUEST", "FAIL"))
    st, body = call("POST", "/account/deletion", {"password": PASSWORD}, a_tok)
    ad = must("注销申请受理", st, body, lambda d: d.get("status") == "PENDING" and bool(d.get("requestId")))
    req_a1 = str(ad["requestId"])
    delta = (parse_dt(ad["executeAt"]) - parse_dt(ad["requestedAt"])).total_seconds()
    check("注销冷静期 7 天，响应含申请/执行时间", abs(delta - 7 * 86400) < 5 and bool(ad.get("message")), delta)
    st, body = call("GET", "/auth/me", token=a_tok)
    check("注销申请后旧 JWT 立即失效 → 401/20002", st == 401 and body.get("code") == 20002, (st, body))
    st, body = call("POST", "/auth/login", {"username": a_name, "password": PASSWORD})
    check("注销冷静期内无法登录 → 20103", body.get("code") == 20103, (st, body))
    st, body = call("GET", f"/community/articles/{a_article_id}", token=c_tok)
    check("冷静期文章详情公开不可见 → 30301", body.get("code") == 30301, (st, body))
    st, body = call("GET", f"/community/articles?page=1&size=50&keyword={urllib.parse.quote(a_title)}")
    listed = (body.get("data") or {}).get("records") or []
    check("冷静期文章公开列表不出现", not any(str(x.get("id")) == a_article_id for x in listed),
          [x.get("id") for x in listed])
    texts = comment_texts(c_tok, s_id)
    _, s_detail = get_article(c_tok, s_id)
    check("冷静期评论公开隐藏，文章评论计数扣减 2→1",
          a_comment_text not in texts and c_comment_text in texts and s_detail.get("commentCount") == 1,
          (texts, s_detail.get("commentCount")))
    st, body = call("POST", "/account/deletion/cancel", {"username": a_name, "password": "WrongPass123"})
    check("撤回注销密码错误 → 403/30505", st == 403 and body.get("code") == 30505, (st, body))
    check("撤回密码错误同样落 FAIL 隐私审计", audit_count(a_id, "DELETE_CANCEL", "FAIL") >= 1,
          audit_count(a_id, "DELETE_CANCEL", "FAIL"))
    st, body = call("POST", "/account/deletion/cancel", {"username": a_name, "password": PASSWORD})
    check("公开撤回注销成功", st == 200 and body.get("code") == 0 and "撤回" in str(body.get("data")), body)
    a_tok2 = login_ok(a_name)
    check("撤回后可重新登录", bool(a_tok2), frozen(a_name))
    st, body = call("GET", "/auth/me", token=a_tok)
    check("撤回后申请前的旧 JWT 仍失效", st == 401 and body.get("code") == 20002, (st, body))
    _, a_detail = get_article(c_tok, a_article_id)
    texts = comment_texts(c_tok, s_id)
    _, s_detail = get_article(c_tok, s_id)
    check("撤回后文章/评论恢复公开，评论计数恢复 1→2",
          a_detail.get("id") is not None and str(a_detail.get("id")) == a_article_id
          and a_comment_text in texts and s_detail.get("commentCount") == 2,
          (a_detail.get("id"), texts, s_detail.get("commentCount")))
    st, body = call("POST", "/account/deletion/cancel", {"username": a_name, "password": PASSWORD})
    check("重复撤回 → 409/30502", st == 409 and body.get("code") == 30502, (st, body))
    requests_a = ledger_events(a_id, "DELETE_REQUEST")
    cancels_a = ledger_events(a_id, "DELETE_CANCEL")
    check("独立台账记录 DELETE_REQUEST/DELETE_CANCEL 与原 requestId",
          len(requests_a) >= 1 and len(cancels_a) >= 1
          and any(str(e.get("requestId")) == req_a1 for e in cancels_a)
          and any("scope" in e for e in requests_a), ledger_entries()[-3:])
    check("隐私审计记录注销申请与撤回（OK）",
          audit_count(a_id, "DELETE_REQUEST", "OK") >= 1 and audit_count(a_id, "DELETE_CANCEL", "OK") >= 1,
          (audit_count(a_id, "DELETE_REQUEST"), audit_count(a_id, "DELETE_CANCEL")))

    # ---------------- 4. 到期清理、匿名化与同名重新注册 ----------------
    st, body = call("POST", "/account/deletion", {"password": PASSWORD}, a_tok2)
    ad2 = must("再次申请注销", st, body, lambda d: d.get("status") == "PENDING")
    req_a2 = str(ad2["requestId"])
    sql(f"UPDATE t_account_deletion_request SET execute_at=DATE_SUB(NOW(), INTERVAL 1 MINUTE) WHERE id={req_a2}")
    completed = wait_request_status(req_a2)
    check("到期申请被定时清理为 COMPLETED", completed,
          sql(f"SELECT status, IFNULL(last_error,'') FROM t_account_deletion_request WHERE id={req_a2}"))
    a_row = sql(f"SELECT username, nickname, status, deleted, role FROM t_user WHERE id={a_id}").split("\t")
    digest_a = sql(f"SELECT IFNULL(verification_digest,'') FROM t_account_deletion_request WHERE id={req_a2}")
    check("清理后 t_user 匿名化：deleted_<id>/已注销用户/禁用/已删除/USER",
          len(a_row) >= 4 and a_row[0] == f"deleted_{a_id}" and a_row[1] == "已注销用户"
          and a_row[2] == "1" and a_row[3] == "1" and a_row[4] == "USER", a_row)
    check("注销请求保存 64 位验证摘要且无错误", len(digest_a) == 64 and sql(f"SELECT IFNULL(last_error,'') FROM t_account_deletion_request WHERE id={req_a2}") == "",
          (len(digest_a), digest_a))
    count_queries = {
        "activeUser": f"SELECT COUNT(*) FROM t_user WHERE id={a_id} AND deleted=0",
        "articles": f"SELECT COUNT(*) FROM t_community_article WHERE user_id={a_id}",
        "comments": f"SELECT COUNT(*) FROM t_community_comment WHERE user_id={a_id}",
        "likes": f"SELECT COUNT(*) FROM t_community_like WHERE user_id={a_id}",
        "favorites": f"SELECT COUNT(*) FROM t_community_favorite WHERE user_id={a_id}",
        "notifications": f"SELECT COUNT(*) FROM t_notification WHERE user_id={a_id}",
        "reports": f"SELECT COUNT(*) FROM t_community_report WHERE reporter_id={a_id} OR target_user_id={a_id}",
        "appeals": f"SELECT COUNT(*) FROM t_community_appeal WHERE appellant_id={a_id}",
        "actions": f"SELECT COUNT(*) FROM t_moderation_action WHERE target_user_id={a_id} OR actor_id={a_id}",
        "plans": f"SELECT COUNT(*) FROM t_travel_plan WHERE user_id={a_id}",
        "chatSessions": f"SELECT COUNT(*) FROM t_chat_session WHERE user_id={a_id}",
        "chatMessages": f"SELECT COUNT(*) FROM t_chat_message WHERE user_id={a_id}",
        "exports": f"SELECT COUNT(*) FROM t_account_export_request WHERE user_id={a_id}",
    }
    leftovers = {k: sql(q) for k, q in count_queries.items()}
    check("清理后按 userId 核验所有个人数据表计数为 0", all(v == "0" for v in leftovers.values()), leftovers)
    st, body = call("GET", f"/community/articles/{a_article_id}", token=c_tok)
    texts = comment_texts(c_tok, s_id)
    _, s_detail = get_article(c_tok, s_id)
    check("清理后旧文章/评论不可见，评论计数保持 1",
          body.get("code") == 30301 and a_comment_text not in texts and s_detail.get("commentCount") == 1,
          (body.get("code"), s_detail.get("commentCount")))
    completes_a = ledger_events(a_id, "DELETE_COMPLETE")
    check("独立台账含 DELETE_COMPLETE、摘要与清理计数",
          len(completes_a) >= 1 and completes_a[-1].get("digest") == digest_a
          and isinstance(completes_a[-1].get("counts"), dict) and str(completes_a[-1].get("requestId")) == req_a2,
          completes_a[-1:] )
    check("隐私审计记录 DELETE_COMPLETE（OK）", audit_count(a_id, "DELETE_COMPLETE", "OK") >= 1,
          audit_count(a_id, "DELETE_COMPLETE"))
    st, body = call("POST", "/auth/register", {"username": a_name, "password": PASSWORD, "nickname": "Renewed"})
    check("注销后释放原用户名，可重新注册", st == 200 and body.get("code") == 0, (st, body))
    new_tok = login_ok(a_name)
    new_me = me(new_tok) if new_tok else {}
    new_a_id = str(new_me.get("id"))
    check("同名重新注册得到全新账号 ID", bool(new_tok) and new_a_id not in ("", "None", a_id)
          and new_me.get("username") == a_name and new_me.get("role") == "USER", new_me)
    st, body = call("GET", "/community/me/articles?page=1&size=20", token=new_tok)
    mine_data = body.get("data") or {}
    check("新账号不继承旧文章/评论（旧数据不复活）",
          (mine_data.get("total") in (0, None)) and not (mine_data.get("records") or []), mine_data)
    st, body = call("GET", f"/community/articles/{a_article_id}", token=c_tok)
    st_old, body_old = call("GET", "/auth/me", token=a_tok2)
    check("旧文章仍不可见且旧 JWT 不因同名新注册复活",
          body.get("code") == 30301 and st_old == 401 and body_old.get("code") == 20002,
          (body.get("code"), st_old, body_old.get("code")))

    # ---------------- 5. 备份恢复重放与幂等 ----------------
    sql("DROP TABLE IF EXISTS tmp_pv_user")
    sql("DROP TABLE IF EXISTS tmp_pv_article")
    sql("DROP TABLE IF EXISTS tmp_pv_notif")
    sql(f"CREATE TABLE tmp_pv_user AS SELECT * FROM t_user WHERE id={b_id}")
    sql(f"CREATE TABLE tmp_pv_article AS SELECT * FROM t_community_article WHERE user_id={b_id}")
    sql(f"CREATE TABLE tmp_pv_notif AS SELECT * FROM t_notification WHERE user_id={b_id}")
    backup_notifs = sql("SELECT COUNT(*) FROM tmp_pv_notif")
    st, body = call("POST", "/account/deletion", {"password": PASSWORD}, b_tok)
    bd = must("注销 B 申请受理", st, body, lambda d: d.get("status") == "PENDING")
    req_b = str(bd["requestId"])
    sql(f"UPDATE t_account_deletion_request SET execute_at=DATE_SUB(NOW(), INTERVAL 1 MINUTE) WHERE id={req_b}")
    completed_b = wait_request_status(req_b)
    b_row = sql(f"SELECT username, status, deleted FROM t_user WHERE id={b_id}").split("\t")
    check("B 到期清理完成并匿名化", completed_b and b_row[0] == f"deleted_{b_id}"
          and b_row[1] == "1" and b_row[2] == "1", (completed_b, b_row))
    st, body = call("GET", f"/community/articles/{b_article_id}", token=c_tok)
    check("B 清理后文章不可见、通知清零",
          body.get("code") == 30301
          and sql(f"SELECT COUNT(*) FROM t_notification WHERE user_id={b_id}") == "0"
          and int(backup_notifs or "0") >= 1, backup_notifs)
    # 模拟从删除前备份恢复 B 的账号/文章/通知（先清掉清理后留在库中的匿名化行，模拟整库恢复覆盖）
    sql(f"DELETE FROM t_user WHERE id={b_id}")
    sql(f"DELETE FROM t_community_article WHERE user_id={b_id}")
    sql(f"DELETE FROM t_notification WHERE user_id={b_id}")
    sql("INSERT INTO t_user SELECT * FROM tmp_pv_user")
    sql("INSERT INTO t_community_article SELECT * FROM tmp_pv_article")
    sql("INSERT INTO t_notification SELECT * FROM tmp_pv_notif")
    st, body = call("GET", f"/community/articles/{b_article_id}", token=c_tok)
    restored_tok = login_ok(b_name)
    check("模拟备份恢复：B 账号/文章/通知恢复可见可登录",
          body.get("code") == 0 and bool(restored_tok)
          and sql(f"SELECT COUNT(*) FROM t_user WHERE id={b_id} AND deleted=0") == "1",
          (body.get("code"), frozen(b_name)))
    st, body = call("POST", "/account/admin/deletion/replay", token=m1_tok)
    check("非管理员（审核员）台账重放 → 403/20003", st == 403 and body.get("code") == 20003, (st, body))
    st, body = call("POST", "/account/admin/deletion/replay", token=c_tok)
    check("普通用户台账重放 → 403/20003", st == 403 and body.get("code") == 20003, (st, body))
    check("非管理员重放被拒写 FAIL 隐私审计",
          audit_count(m1_id, "DELETE_REPLAY", "FAIL") >= 1 and audit_count(c_id, "DELETE_REPLAY", "FAIL") >= 1,
          (audit_count(m1_id, "DELETE_REPLAY", "FAIL"), audit_count(c_id, "DELETE_REPLAY", "FAIL")))
    replay_before = len(ledger_events(b_id, "DELETE_REPLAY"))
    st, body = call("POST", "/account/admin/deletion/replay", token=primary_tok)
    replay_data = must("管理员按独立台账重放", st, body,
                       lambda d: isinstance(d.get("failedUsers"), list) and "usersReplayed" in d)
    check("台账重放处理 A、B 且无失败", replay_data.get("usersReplayed") == 2 and replay_data.get("failedUsers") == [], replay_data)
    b_row2 = sql(f"SELECT username, status, deleted FROM t_user WHERE id={b_id}").split("\t")
    st, body = call("GET", f"/community/articles/{b_article_id}", token=c_tok)
    b_login = frozen(b_name)
    check("重放后恢复的 B 再次被清理并匿名化",
          b_row2[0] == f"deleted_{b_id}" and b_row2[1] == "1" and b_row2[2] == "1"
          and body.get("code") == 30301
          and sql(f"SELECT COUNT(*) FROM t_notification WHERE user_id={b_id}") == "0"
          and ("code=20102" in b_login or "code=20103" in b_login), (b_row2, body.get("code"), b_login))
    replay_after = len(ledger_events(b_id, "DELETE_REPLAY"))
    check("台账记录 DELETE_REPLAY，隐私审计记录重放",
          replay_after > replay_before and audit_count(b_id, "DELETE_REPLAY") >= 1,
          (replay_before, replay_after, audit_count(b_id, "DELETE_REPLAY")))
    a_new_row = sql(f"SELECT COUNT(*) FROM t_user WHERE id={new_a_id} AND username='{a_name}' AND deleted=0 AND status=0")
    a_new_tok = login_ok(a_name)
    check("重放按 userId，不误伤注销后同名新注册的 A 新账号",
          a_new_row == "1" and bool(a_new_tok) and str(me(a_new_tok).get("id")) == new_a_id
          and sql(f"SELECT COUNT(*) FROM t_user WHERE username='{a_name}' AND deleted=0") == "1",
          (a_new_row, frozen(a_name)))
    st, body = call("POST", "/account/admin/deletion/replay", token=primary_tok)
    replay2 = must("再次重放幂等", st, body, lambda d: d.get("failedUsers") == [] and d.get("usersReplayed") == 2)
    replay_after2 = len(ledger_events(b_id, "DELETE_REPLAY"))
    check("重复重放幂等并追加 DELETE_REPLAY 台账",
          replay_after2 > replay_after and sql(f"SELECT COUNT(*) FROM t_user WHERE id={b_id} AND deleted=1") == "1"
          and sql(f"SELECT COUNT(*) FROM t_community_article WHERE user_id={b_id}") == "0",
          (replay_after, replay_after2, replay2))

    # ---------------- 6. 隐私审计只追加触发器 ----------------
    upd_err = sql_fail(f"UPDATE t_privacy_audit_log SET result='FAIL' WHERE user_id={c_id} LIMIT 1")
    del_err = sql_fail(f"DELETE FROM t_privacy_audit_log WHERE user_id={c_id} LIMIT 1")
    check("隐私审计 UPDATE/DELETE 被触发器拒绝",
          "append-only" in upd_err and "append-only" in del_err, (upd_err[:160], del_err[:160]))
    sql("DROP TABLE IF EXISTS tmp_pv_user")
    sql("DROP TABLE IF EXISTS tmp_pv_article")
    sql("DROP TABLE IF EXISTS tmp_pv_notif")

    failures = [r for r in RESULTS if not r[1]]
    print(f"\n共 {len(RESULTS)} 项检查：PASS {len(RESULTS) - len(failures)} / FAIL {len(failures)}")
    print(f"ARTIFACTS stamp={STAMP} exporter={c_name} deletedA={a_name} deletedB={b_name} newA={new_a_id} s_article={s_id}")
    return 1 if failures else 0


if __name__ == "__main__":
    raise SystemExit(main())
