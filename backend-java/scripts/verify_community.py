"""旅行社区端到端验证（真实 Java + MySQL；不 mock 权限/状态机）。

用法：
    backend-ai/.venv/Scripts/python.exe backend-java/scripts/verify_community.py
    # 可选环境变量：COMMUNITY_ADMIN_USER / COMMUNITY_ADMIN_PASSWORD（默认本机 dev 测试账号）
    #              COMMUNITY_BASE_URL（默认 http://localhost:8080/api）

覆盖：草稿→提交→管理员通过/驳回/下架；公开可见性；越权 403；点赞/收藏幂等；
评论新增/删除权限与计数；已完成行程生成 AI 标记草稿；参数校验。

注意：脚本会创建测试账号、文章并完成一份真实模型生成的计划（用于 from-plan），
只应指向 dev 环境；所有 id 使用字符串，不转 Number。
"""
from __future__ import annotations

import json
import os
import sys
import time
import urllib.error
import urllib.request
import uuid

BASE = os.environ.get("COMMUNITY_BASE_URL", "http://localhost:8080/api").rstrip("/")
ADMIN_USER = os.environ.get("COMMUNITY_ADMIN_USER", "wx95447477")
ADMIN_PASSWORD = os.environ.get("COMMUNITY_ADMIN_PASSWORD", "weather12345")
PASSWORD = "community12345"
STAMP = str(int(time.time()))[-8:]
AUTHOR = f"com_a_{STAMP}"
OTHER = f"com_b_{STAMP}"

opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
RESULTS: list[tuple[str, bool, str]] = []


def call(method: str, path: str, body=None, token: str | None = None, timeout: int = 60):
    data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(BASE + path, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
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
    print(("PASS " if ok else "FAIL ") + name + ("" if ok else f" -> {detail}"))
    return bool(ok)


def register_and_login(username: str) -> str:
    call("POST", "/auth/register", {"username": username, "password": PASSWORD, "nickname": username})
    status, body = call("POST", "/auth/login", {"username": username, "password": PASSWORD})
    token = (body.get("data") or {}).get("accessToken")
    if not token:
        print(f"LOGIN_FAILED user={username} http={status} body={json.dumps(body, ensure_ascii=False)[:300]}")
        raise SystemExit(2)
    return token


def login(username: str, password: str) -> str | None:
    _, body = call("POST", "/auth/login", {"username": username, "password": password})
    return (body.get("data") or {}).get("accessToken")


def find_article(page_body, article_id: str) -> dict | None:
    for a in (page_body.get("data") or {}).get("records") or []:
        if str(a.get("id")) == article_id:
            return a
    return None


def main() -> int:
    print(f"社区 E2E  base={BASE} author={AUTHOR} other={OTHER}")
    author_token = register_and_login(AUTHOR)
    other_token = register_and_login(OTHER)
    admin_token = login(ADMIN_USER, ADMIN_PASSWORD)
    if not admin_token:
        print(f"ADMIN_LOGIN_FAILED user={ADMIN_USER}")
        return 2
    _, me = call("GET", "/auth/me", token=admin_token)
    check("管理员账号角色为 ADMIN", (me.get("data") or {}).get("role") == "ADMIN", me)

    # ---------------- 0 管理员自审隔离（作者兼 ADMIN 不能审核自己） ----------------
    own_payload = {
        "title": f"管理员自审隔离测试 · {STAMP}",
        "summary": "验证作者兼管理员不能审核自己的文章",
        "content": "# 自审隔离测试\n\n这篇用于验证管理员自审隔离。",
        "category": "其他", "destination": "成都", "days": 1, "tags": "",
    }
    st, body = call("POST", "/community/articles", own_payload, admin_token)
    own_id = str((body.get("data") or {}).get("id") or "")
    st, body = call("POST", f"/community/articles/{own_id}/submit", token=admin_token)
    check("管理员自审用例：本人文章正常进入 PENDING", st == 200 and body.get("code") == 0
          and (body.get("data") or {}).get("status") == "PENDING", body)
    st, body = call("POST", f"/community/admin/articles/{own_id}/approve", token=admin_token)
    check("作者兼管理员不能通过自己的文章（403）", st == 403 and body.get("code") == 20003, body)
    st, body = call("POST", f"/community/admin/articles/{own_id}/reject",
                    {"reason": "自审隔离测试"}, admin_token)
    check("作者兼管理员不能驳回自己的文章（403）", st == 403 and body.get("code") == 20003, body)
    st, body = call("GET", f"/community/articles/{own_id}", token=admin_token)
    check("自审被拒后文章状态仍为 PENDING",
          (body.get("data") or {}).get("status") == "PENDING" and
          (body.get("data") or {}).get("canModerate") is False, body)
    st, body = call("DELETE", f"/community/articles/{own_id}", token=admin_token)
    check("清理管理员自审测试文章", st == 200 and body.get("code") == 0, body)

    # ---------------- 1 创建草稿 ----------------
    title = f"成都三日美食慢游 · {STAMP}"
    clean_content = (
        "# 成都三日美食慢游\n\n"
        "## Day 1\n- 上午：老城街巷漫步\n- 午餐：本地小吃街\n\n"
        "## Day 2\n- 公园茶馆体验\n- 傍晚河畔散步\n\n"
        "## 实用提示\n- 热门餐馆建议错峰前往\n- 具体价格与开放时间请以现场为准\n"
    )
    payload = {
        "title": title,
        "summary": "一份写给朋友的成都三日吃喝路线，节奏不赶。",
        "content": clean_content,
        "category": "美食",
        "destination": "成都",
        "days": 3,
        "tags": "成都, 美食, 慢旅行",
    }
    st, body = call("POST", "/community/articles", payload, author_token)
    article = body.get("data") or {}
    article_id = str(article.get("id") or "")
    check("创建文章返回 DRAFT 且标记可编辑",
          st == 200 and body.get("code") == 0 and article.get("status") == "DRAFT"
          and article.get("canEdit") is True and bool(article_id), body)
    check("新建文章 aiGenerated=false、计数为 0",
          article.get("aiGenerated") is False and article.get("likeCount") == 0
          and article.get("commentCount") == 0 and article.get("favoriteCount") == 0, article)
    check("标签规范化为数组", article.get("tags") == ["成都", "美食", "慢旅行"], article.get("tags"))

    # 未登录不可访问
    st_noauth, body_noauth = call("GET", "/community/articles")
    check("未登录访问社区被 401 拒绝", st_noauth == 401 and body_noauth.get("code") in (20001, 20002),
          f"http={st_noauth} code={body_noauth.get('code')}")

    # 草稿不公开
    _, public_before = call("GET", f"/community/articles?keyword={STAMP}", token=other_token)
    check("草稿不出现在公开列表", find_article(public_before, article_id) is None, public_before.get("data"))
    st, body = call("GET", f"/community/articles/{article_id}", token=other_token)
    check("他人读草稿返回文章不存在", st == 200 and body.get("code") == 30301, body)

    # 作者编辑草稿
    edited_payload = dict(payload, title=title + "（修订）")
    st, body = call("PUT", f"/community/articles/{article_id}", edited_payload, author_token)
    updated = body.get("data") or {}
    check("作者编辑草稿成功", st == 200 and body.get("code") == 0
          and updated.get("title") == edited_payload["title"] and updated.get("status") == "DRAFT", body)

    # 其他用户不能编辑/删除/提交作者文章
    st, body = call("PUT", f"/community/articles/{article_id}", payload, other_token)
    check("他人编辑文章被 403 拒绝", st == 403 and body.get("code") == 20003, body)
    st, body = call("POST", f"/community/articles/{article_id}/submit", token=other_token)
    check("他人提交文章被 403 拒绝", st == 403 and body.get("code") == 20003, body)
    st, body = call("DELETE", f"/community/articles/{article_id}", token=other_token)
    check("他人删除文章被 403 拒绝", st == 403 and body.get("code") == 20003, body)

    # ---------------- 2 提交审核 ----------------
    st, body = call("POST", f"/community/articles/{article_id}/submit", token=author_token)
    submitted = body.get("data") or {}
    check("作者提交后进入 PENDING", st == 200 and body.get("code") == 0
          and submitted.get("status") == "PENDING" and submitted.get("canEdit") is False, body)
    _, public_pending = call("GET", f"/community/articles?keyword={STAMP}", token=other_token)
    check("待审核文章仍不公开", find_article(public_pending, article_id) is None, public_pending.get("data"))
    st, body = call("POST", f"/community/articles/{article_id}/like", token=other_token)
    check("待审核文章不可点赞", body.get("code") == 30302, body)
    st, body = call("POST", f"/community/articles/{article_id}/comments",
                    {"content": "抢先评论"}, other_token)
    check("待审核文章不可评论", body.get("code") == 30302, body)

    st, body = call("GET", "/community/admin/articles", token=author_token)
    check("非管理员访问审核台列表被 403 拒绝", st == 403 and body.get("code") == 20003, body)
    st, body = call("POST", f"/community/admin/articles/{article_id}/approve", token=author_token)
    check("非管理员不能自行通过审核", st == 403 and body.get("code") == 20003, body)
    st, body = call("POST", f"/community/admin/articles/{article_id}/approve", token=other_token)
    check("另一普通用户也不能通过审核", st == 403 and body.get("code") == 20003, body)

    _, admin_pending = call("GET", "/community/admin/articles?status=PENDING&size=50", token=admin_token)
    check("管理员待审列表包含该文章", find_article(admin_pending, article_id) is not None,
          admin_pending.get("data"))

    # 非法的状态过滤
    st, body = call("GET", "/community/admin/articles?status=WHATEVER", token=admin_token)
    check("审核列表非法状态返回明确的 10001", body.get("code") == 10001, body)

    # ---------------- 3 通过并公开 ----------------
    st, body = call("POST", f"/community/admin/articles/{article_id}/approve", token=admin_token)
    check("管理员通过审核", st == 200 and body.get("code") == 0, body)
    _, public_after = call("GET", f"/community/articles?keyword={STAMP}", token=other_token)
    card = find_article(public_after, article_id)
    check("通过后文章出现在公开列表且状态 PUBLISHED",
          card is not None and card.get("status") == "PUBLISHED", card)

    st, detail1 = call("GET", f"/community/articles/{article_id}", token=other_token)
    d1 = detail1.get("data") or {}
    check("其他用户可读已发布详情", st == 200 and detail1.get("code") == 0
          and d1.get("status") == "PUBLISHED" and clean_content[:20] in (d1.get("content") or ""), detail1)
    check("非作者/非管理员 canEdit=false", d1.get("canEdit") is False
          and d1.get("canDelete") is False and d1.get("canModerate") is False, d1)
    _, detail2 = call("GET", f"/community/articles/{article_id}", token=other_token)
    check("打开已发布详情会增加阅读数", (detail2.get("data") or {}).get("viewCount", 0) > d1.get("viewCount", 0),
          f"before={d1.get('viewCount')} after={(detail2.get('data') or {}).get('viewCount')}")

    # 已发布后不允许作者编辑
    st, body = call("PUT", f"/community/articles/{article_id}", payload, author_token)
    check("已发布文章不能被作者编辑", body.get("code") == 30302, body)

    # ---------------- 4 点赞 / 收藏幂等 ----------------
    st, body = call("POST", f"/community/articles/{article_id}/like", token=other_token)
    r = body.get("data") or {}
    check("点赞成功且计数=1", st == 200 and body.get("code") == 0 and r.get("liked") is True
          and r.get("likeCount") == 1, body)
    st, body = call("POST", f"/community/articles/{article_id}/like", token=other_token)
    r = body.get("data") or {}
    check("重复点赞幂等，计数仍=1", st == 200 and body.get("code") == 0 and r.get("likeCount") == 1, body)
    st, body = call("POST", f"/community/articles/{article_id}/like", token=author_token)
    r = body.get("data") or {}
    check("另一用户点赞后计数=2", r.get("liked") is True and r.get("likeCount") == 2, body)
    st, body = call("DELETE", f"/community/articles/{article_id}/like", token=other_token)
    r = body.get("data") or {}
    check("取消点赞后计数=1 且 liked=false", r.get("liked") is False and r.get("likeCount") == 1, body)
    st, body = call("POST", f"/community/articles/{article_id}/like", token=other_token)
    r = body.get("data") or {}
    check("取消后可再次点赞，计数=2", r.get("liked") is True and r.get("likeCount") == 2, body)

    st, body = call("POST", f"/community/articles/{article_id}/favorite", token=other_token)
    r = body.get("data") or {}
    check("收藏成功且计数=1", r.get("favorited") is True and r.get("favoriteCount") == 1, body)
    st, body = call("POST", f"/community/articles/{article_id}/favorite", token=other_token)
    r = body.get("data") or {}
    check("重复收藏幂等，计数仍=1", r.get("favoriteCount") == 1, body)
    _, fav_page = call("GET", "/community/me/favorites", token=other_token)
    check("收藏列表包含该文章", find_article(fav_page, article_id) is not None, fav_page.get("data"))
    st, body = call("DELETE", f"/community/articles/{article_id}/favorite", token=other_token)
    r = body.get("data") or {}
    check("取消收藏后计数=0", r.get("favorited") is False and r.get("favoriteCount") == 0, body)
    st, body = call("POST", f"/community/articles/{article_id}/favorite", token=other_token)
    r = body.get("data") or {}
    check("取消后可再次收藏，计数=1", r.get("favorited") is True and r.get("favoriteCount") == 1, body)

    # ---------------- 5 评论 ----------------
    st, body = call("POST", f"/community/articles/{article_id}/comments",
                    {"content": "很实用的路线，谢谢分享。"}, other_token)
    c1 = body.get("data") or {}
    c1_id = str(c1.get("id") or "")
    check("普通用户发表评论成功", st == 200 and body.get("code") == 0 and bool(c1_id)
          and c1.get("content") == "很实用的路线，谢谢分享。", body)
    st, body = call("POST", f"/community/articles/{article_id}/comments",
                    {"content": "补充：记得穿舒服的鞋。"}, author_token)
    c2_id = str((body.get("data") or {}).get("id") or "")
    check("作者也可发表评论", body.get("code") == 0 and bool(c2_id), body)
    _, detail = call("GET", f"/community/articles/{article_id}", token=other_token)
    check("评论后 commentCount=2", (detail.get("data") or {}).get("commentCount") == 2, detail)
    _, clist = call("GET", f"/community/articles/{article_id}/comments?page=1&size=20", token=other_token)
    check("评论列表返回 2 条且按最新优先",
          (clist.get("data") or {}).get("total") == 2
          and len((clist.get("data") or {}).get("records") or []) == 2
          and str((clist.get("data") or {})["records"][0].get("id")) == c2_id, clist)
    st, body = call("DELETE", f"/community/comments/{c2_id}", token=other_token)
    check("非评论作者/文章作者删他人评论被 403 拒绝", st == 403 and body.get("code") == 20003, body)
    st, body = call("DELETE", f"/community/comments/{c1_id}", token=author_token)
    check("文章作者可删除他人评论", st == 200 and body.get("code") == 0, body)
    _, detail = call("GET", f"/community/articles/{article_id}", token=other_token)
    check("删除评论后 commentCount=1", (detail.get("data") or {}).get("commentCount") == 1, detail)

    # ---------------- 6 驳回 -> 编辑回到草稿 -> 重新提交 ----------------
    title2 = f"待驳回的测试稿 · {STAMP}"
    payload2 = {
        "title": title2, "summary": "测试驳回与重新提交", "content": "# 草稿\n\n内容尚不完整。",
        "category": "其他", "destination": "杭州", "days": 2, "tags": "",
    }
    _, body = call("POST", "/community/articles", payload2, author_token)
    a2_id = str((body.get("data") or {}).get("id") or "")
    call("POST", f"/community/articles/{a2_id}/submit", token=author_token)
    st, body = call("POST", f"/community/admin/articles/{a2_id}/reject", {"reason": ""}, admin_token)
    check("驳回必须填写原因（10001）", body.get("code") == 10001, body)
    st, body = call("POST", f"/community/admin/articles/{a2_id}/reject",
                    {"reason": "缺少实用信息，请补充具体经验后再提交。"}, admin_token)
    check("管理员驳回成功", st == 200 and body.get("code") == 0, body)
    _, body = call("GET", f"/community/articles/{a2_id}", token=author_token)
    d2 = body.get("data") or {}
    check("被驳回文章仅作者可见且带原因",
          d2.get("status") == "REJECTED" and "缺少实用信息" in (d2.get("rejectReason") or ""), d2)
    _, body = call("GET", f"/community/articles/{a2_id}", token=other_token)
    check("被驳回文章对他人不可见", body.get("code") == 30301, body)
    st, body = call("PUT", f"/community/articles/{a2_id}",
                    dict(payload2, content="# 修订稿\n\n补充了交通、步行强度与预约建议。"),
                    author_token)
    d3 = body.get("data") or {}
    check("被驳回文章编辑后回到 DRAFT 且清空驳回信息",
          st == 200 and body.get("code") == 0 and d3.get("status") == "DRAFT"
          and d3.get("rejectReason") in (None, ""), body)
    call("POST", f"/community/articles/{a2_id}/submit", token=author_token)
    st, body = call("POST", f"/community/admin/articles/{a2_id}/approve", token=admin_token)
    check("修改后重新提交并审核通过", st == 200 and body.get("code") == 0, body)

    # ---------------- 7 下架 ----------------
    st, body = call("POST", f"/community/admin/articles/{article_id}/takedown",
                    {"reason": "测试下架"}, admin_token)
    check("管理员下架已发布文章", st == 200 and body.get("code") == 0, body)
    _, public_after_down = call("GET", f"/community/articles?keyword={STAMP}", token=other_token)
    check("下架文章从公开列表消失", find_article(public_after_down, article_id) is None,
          public_after_down.get("data"))
    _, body = call("GET", f"/community/articles/{article_id}", token=other_token)
    check("下架文章对他人不可见", body.get("code") == 30301, body)
    _, body = call("GET", f"/community/articles/{article_id}", token=author_token)
    check("作者仍能查看下架文章与原因",
          (body.get("data") or {}).get("status") == "ARCHIVED"
          and (body.get("data") or {}).get("rejectReason") == "测试下架", body)

    # ---------------- 8 参数校验 ----------------
    st, body = call("POST", "/community/articles",
                    dict(payload, title="", content="x"), author_token)
    check("标题为空被参数校验拒绝（HTTP 400 / 10002）",
          st == 400 and body.get("code") == 10002, f"http={st} {body}")
    st, body = call("POST", "/community/articles",
                    dict(payload, category="购物"), author_token)
    check("非法分类返回业务错误（10001）", body.get("code") == 10001, body)
    st, body = call("POST", "/community/articles",
                    dict(payload, tags="a,b,c,d,e,f"), author_token)
    check("超过 5 个标签被拒绝（10001）", body.get("code") == 10001, body)
    st, body = call("POST", f"/community/articles/{a2_id}/comments",
                    {"content": "x" * 501}, other_token)
    check("超过 500 字的评论被参数校验拒绝（HTTP 400 / 10002）",
          st == 400 and body.get("code") == 10002, f"http={st} {body}")

    # ---------------- 9 已完成行程 -> AI 标注草稿 ----------------
    plan_id = ""
    for attempt in range(1, 3):
        st, body = call("POST", "/plans/generate", {
            "messages": [{"role": "user", "content": "帮我规划成都三天，两个人，喜欢美食"}],
            "clientRequestId": uuid.uuid4().hex,
        }, author_token, timeout=300)
        plan_id = str((body.get("data") or {}).get("planId") or "")
        if st == 200 and body.get("code") == 0 and plan_id:
            break
        print(f"plan generation attempt {attempt} failed: {str(body)[:240]}")
    check("真实模型生成测试计划", bool(plan_id), "两次生成都失败")
    if plan_id:
        st, body = call("POST", f"/community/articles/from-plan/{plan_id}", token=author_token)
        check("未完成的行程不能生成游记（30304）", body.get("code") == 30304, body)
        call("POST", f"/plans/{plan_id}/confirm", token=author_token)
        call("POST", f"/plans/{plan_id}/start", {}, author_token)
        call("POST", f"/plans/{plan_id}/complete", token=author_token)
        st, body = call("POST", f"/community/articles/from-plan/{plan_id}", token=author_token)
        fp = body.get("data") or {}
        fp_id = str(fp.get("id") or "")
        check("已完成行程生成游记草稿", st == 200 and body.get("code") == 0
              and fp.get("status") == "DRAFT" and fp_id, body)
        check("AI 来源标记与 planId 保留", fp.get("aiGenerated") is True
              and str(fp.get("planId")) == plan_id, fp)
        check("草稿正文包含每日行程与 AI 说明",
              "## Day 1" in (fp.get("content") or "") and "AI 根据已完成行程自动整理" in (fp.get("content") or ""),
              (fp.get("content") or "")[:200])
        _, public_fp = call("GET", f"/community/articles?keyword={STAMP}", token=other_token)
        check("AI 草稿在审核前不公开", find_article(public_fp, fp_id) is None, public_fp.get("data"))
        st, body = call("POST", f"/community/articles/from-plan/{plan_id}", token=other_token)
        check("不能拿别人的行程生成游记（被拒绝）", body.get("code") != 0, body)
        if fp_id:
            st, body = call("POST", f"/community/articles/{fp_id}/submit", token=author_token)
            check("AI 草稿由作者显式提交审核", body.get("code") == 0
                  and (body.get("data") or {}).get("status") == "PENDING", body)
            st, body = call("POST", f"/community/admin/articles/{fp_id}/approve", token=admin_token)
            check("AI 草稿经管理员通过后才发布",
                  body.get("code") == 0, body)
            # AI 游记标题来自计划标题、不含测试 STAMP，不能用 keyword 查；按他人身份读详情确认公开与标识
            _, fp_detail = call("GET", f"/community/articles/{fp_id}", token=other_token)
            fp_pub = fp_detail.get("data") or {}
            check("AI 游记公开后他人可读且保留 AI 辅助标识",
                  fp_detail.get("code") == 0 and fp_pub.get("status") == "PUBLISHED"
                  and fp_pub.get("aiGenerated") is True, fp_detail)

    passed = sum(1 for _, ok, _ in RESULTS if ok)
    failed = [(n, d) for n, ok, d in RESULTS if not ok]
    print(f"\n共 {len(RESULTS)} 项检查：PASS {passed} / FAIL {len(failed)}")
    if failed:
        print("失败项：")
        for n, d in failed:
            print(f" - {n}: {d[:300]}")
    print(f"ARTIFACTS author={AUTHOR} other={OTHER}")
    return 0 if not failed else 1


if __name__ == "__main__":
    raise SystemExit(main())
