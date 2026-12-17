"""Permission requests and the Keycloak test as the movement programme has them (owner, 17 Dec 2026), pressed through on the real screens.
IT CHANGES DATA: only on a throw-away copy.

  sh ops/local/trial-copy.sh up <dump>
  BASE=http://localhost:8099 OUT=<folder> python tests/acceptance/access-parity.py
"""
import os
import subprocess
import sys
from pathlib import Path

from playwright.sync_api import sync_playwright

sys.stdout.reconfigure(encoding="utf-8")
BASE = os.environ.get("BASE", "http://localhost:8099")
OUT = Path(os.environ.get("OUT", "docs/evidence/parity-20261217"))
ASKER, SECOND, REVIEWER, ADMIN = (os.environ.get(k, d) for k, d in (("ASKER", "full26.u09"), ("SECOND", "full26.u06"), ("REVIEWER", "full26.u14"), ("ADMIN", "admin")))
if ":8088" in BASE:
    raise SystemExit("This run changes data: give the address of a throw-away copy, never the installation itself.")
OUT.mkdir(parents=True, exist_ok=True)
failed = []


def trial(*args):
    return subprocess.run(["sh", "ops/local/trial-copy.sh", *args], capture_output=True, text=True, encoding="utf-8", check=True).stdout.strip()


def ok(cond, what):
    print(("  ok    " if cond else "  FAIL  ") + what)
    if not cond:
        failed.append(what)


with sync_playwright() as p:
    browser = p.chromium.launch(channel="msedge", headless=True)
    errors = []

    def as_(user, theme="light"):
        ctx = browser.new_context(viewport={"width": 1440, "height": 900}, locale="ar-AE", timezone_id="Asia/Dubai")
        ctx.add_cookies([{"name": "MOVER_SESSION", "value": trial("session", user), "url": BASE}])
        page = ctx.new_page()
        page.on("pageerror", lambda e: errors.append(user + ": " + str(e)))
        page.on("response", lambda r: errors.append(f"{user}: {r.status} {r.url}") if r.status >= 500 else None)
        return page

    def shot(page, name, full=True):
        page.wait_for_timeout(300)
        page.screenshot(path=str(OUT / f"{name}.png"), full_page=full)

    t = lambda page, i: page.get_by_test_id(i)

    # 1. somebody with no permission asks, with no reason given
    asker = as_(ASKER)
    asker.goto(BASE)
    t(asker, "access-request").wait_for()
    asker.locator('[data-role="STATIONING_REQUESTER"]').check()
    asker.locator('[data-role="FYI_RECEIVER"]').check()
    send = asker.get_by_role("button", name="إرسال طلب الصلاحية")
    ok(send.is_enabled(), "the reason is optional")
    shot(asker, "1-ask")
    send.click()
    t(asker, "access-withdraw").first.wait_for()
    number = t(asker, "access-mine").locator("li b").first.inner_text()
    ok(t(asker, "access-trail").first.locator(".at-node").count() == 4, "the applicant follows four steps: " + number)
    shot(asker, "2-follow")

    # 2. taken back, and asked again
    second = as_(SECOND)
    second.goto(BASE)
    t(second, "access-request").wait_for()
    second.locator('[data-role="CHAIN_APPROVER"]').check()
    second.get_by_role("button", name="إرسال طلب الصلاحية").click()
    t(second, "access-withdraw").first.click()
    t(second, "ask-ok").wait_for()
    shot(second, "3-withdraw", full=False)
    t(second, "ask-ok").click()
    t(second, "access-withdraw").wait_for(state="detached")
    second.get_by_role("button", name="إرسال طلب الصلاحية").wait_for()
    ok(t(second, "access-status").first.inner_text() == "ملغى", "withdrawn: a new request may be sent")
    second.locator('[data-role="CHAIN_APPROVER"]').check()
    second.get_by_role("button", name="إرسال طلب الصلاحية").click()
    t(second, "access-withdraw").first.wait_for()
    number2 = t(second, "access-mine").locator("li b").first.inner_text()

    # 3. the unit's reviewer is told, and advises
    reviewer = as_(REVIEWER)
    reviewer.wait_for_timeout(3000)
    reviewer.goto(BASE + "/#accessInbox")
    card = reviewer.locator(f'[data-testid="access-item"][data-request="{number}"]')
    card.wait_for()
    notes = reviewer.evaluate("() => fetch('/api/v1/notifications').then(r => r.json())")
    told = [n for n in (notes if isinstance(notes, list) else notes.get("items", [])) if number in n.get("title", "")]
    ok(bool(told) and told[0].get("link") == "#accessInbox", "the reviewer is told, and the notice opens this page")
    ok("الوحدة الرئيسية" in card.get_by_test_id("access-person-card").inner_text(), "the card says who is asking")
    shot(reviewer, "4-review")
    card.get_by_test_id("access-approve").click()
    reviewer.locator('[data-section="advised"]').wait_for()
    ok(reviewer.locator('[data-section="advised"]').inner_text().find(number) >= 0, "advised on: waits for another approver")
    shot(reviewer, "5-advised")

    # 4. the administrator: final approval of one, and the other still with its unit
    admin = as_(ADMIN)
    admin.goto(BASE + "/#accessInbox")
    last = admin.locator(f'[data-testid="access-item"][data-request="{number}"]')
    last.wait_for()
    ok(last.get_attribute("data-final") == "true", "an administrator gives the final approval")
    last.locator('[data-grant="FYI_RECEIVER"] [data-level="BRANCH"]').check()
    last.locator('[data-change-unit="STATIONING_REQUESTER"]').click()
    last.locator(".ad-tree").wait_for()
    shot(admin, "6-final")
    last.locator('[data-change-unit="STATIONING_REQUESTER"]').click()
    under = admin.locator(f'[data-section="unit"] [data-request="{number2}"]')
    ok(under.count() == 1, "and sees what is still with its unit")
    under.get_by_test_id("access-bypass").click()
    t(admin, "ask-reason").fill("المراجع في مهمة")
    shot(admin, "7-bypass", full=False)
    t(admin, "ask-ok").click()
    moved = admin.locator(f'[data-testid="access-item"][data-request="{number2}"]')
    moved.wait_for()
    ok("المراجع في مهمة" in moved.inner_text(), "moved on, recorded with who and why")
    last.get_by_test_id("access-approve").click()
    last.wait_for(state="detached")
    grants = trial("sql", "select m.role_code || ':' || t.include_descendants from membership m join membership_scope_target t on t.membership_id = m.id "
                   f"join person p on p.id = m.person_id where p.username = '{ASKER}' and m.valid_to is null order by 1").splitlines()
    ok(grants == ["FYI_RECEIVER:true", "STATIONING_REQUESTER:false"], "each permission at its own level: " + str(grants))
    shot(admin, "8-desk-after")

    # 5. the applicant's permissions opened, and the log tells all of it
    asker.goto(BASE + "/#requestAccess")
    asker.reload()
    asker.get_by_text("معتمد ومفعّل").first.wait_for()
    log = t(asker, "access-trail").first.inner_text()
    ok("أوصى بـ:" in log and "اعتُمد وفُعِّل:" in log, "the log tells who advised what and what was granted")
    shot(asker, "9-approved")

    # 6. «اختبار الاتصال» of Keycloak, with a half-filled form and with an address that does not answer
    admin.goto(BASE + "/#settings")
    admin.get_by_text("الهوية والدخول").first.click()
    kc = t(admin, "integration-oidc")
    kc.wait_for()
    t(admin, "oidc-test").click()
    result = t(admin, "oidc-test-result")
    result.wait_for()
    ok("الحقول الفارغة" in result.inner_text() and "«المجال (Realm)»" in result.inner_text(), "an empty form: the test names the empty fields")
    kc.scroll_into_view_if_needed()
    kc.screenshot(path=str(OUT / "10-keycloak-empty.png"))
    kc.get_by_label("عنوان خادم Keycloak").fill("https://sso.example.local/realms/corp")
    kc.get_by_label("المجال (Realm)").fill("corp")
    kc.get_by_label("معرّف العميل (Client ID)").fill("tmrkz")
    ok("https://sso.example.local/realms/corp" in t(admin, "oidc-derived").inner_text() and "corp/realms" not in t(admin, "oidc-derived").inner_text(), "the realm's address is reduced to the server's")
    t(admin, "oidc-test").click()
    result.wait_for()
    admin.wait_for_function("() => document.querySelector('[data-testid=oidc-test-result]')?.innerText.includes('تعذر الوصول')", timeout=20000)
    ok(True, "a server that does not answer is named")
    kc.screenshot(path=str(OUT / "11-keycloak-unreachable.png"))

    # 7. the matrix no longer promises a save that nothing waits for
    admin.goto(BASE + "/#permissions")
    admin.wait_for_timeout(1500)
    ok("لا تُطبَّق التغييرات حتى الضغط" not in admin.locator("body").inner_text(), "the permissions page says its columns save at once")
    ok(not errors, "no page error and no failed call: " + "; ".join(errors[:5]))
    browser.close()
print(f"{len(failed)} failed")
sys.exit(1 if failed else 0)
