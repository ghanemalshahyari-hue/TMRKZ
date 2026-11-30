# Status and traceability for the three screen fixes (owner, 30 Nov 2026). Run once from the repository root:
#   python -I docs/evidence/screen-fixes-20261130/docs-append.py
import io


def append(path, text):
    s = io.open(path, encoding='utf-8', newline='').read().rstrip('\r\n')
    io.open(path, 'w', encoding='utf-8', newline='').write(s + '\n' + text)


append('docs/TRACEABILITY.md', '''| FIX-HOME-MAP-TOOLS (owner 30 Nov 2026) | The home map's «طبقات» (background «الشوارع»/«طبيعة الأرض»), «الفلاتر» (permanent, temporary, no stationing, «تحتاج انتباه فقط») and «عرض حسب» (all sites, stationed now, request under review) work; «يُعرض … من … موقعاً» with «إظهار الكل» (`HomePage`, `lib/homeMapView.ts`) | `homeMapView.test.ts`; `screen-fixes.mjs` (Edge on :8088) |
| FIX-KEYCLOAK-LABEL (owner 30 Nov 2026) | The Keycloak card names the sign-in page's button «الدخول الآلي برقم الــــ U» (`IntegrationSettings`) | `screen-fixes.mjs` |
| FIX-MOVED-APPLICANT (owner 30 Nov 2026) | «طلبات الصلاحية» says a moved applicant's request is moved — same number and history — to the new unit's route, and offers «إعادة توجيه الطلب إلى «…»» (REROUTE), as the server does (`AccessInboxPage`, `AccessRequestService.reroute`) | `screen-fixes.mjs` (inbox answered in the browser) |
''')

append('docs/STATUS.md', '''
## Three screen fixes found while writing «دليل تمركز» (30 Nov 2026; owner)
- **Home map:** «طبقات» chooses the background («الشوارع» / «طبيعة الأرض»); «الفلاتر» shows or hides sites by «تمركز دائم», «تمركز
  مؤقت», «دون تمركز» and «تحتاج انتباه فقط»; «عرض حسب» shows all sites, those with a unit stationed now, or those with a request under
  review; a narrowed map says «يُعرض … من … موقعاً» with «إظهار الكل». The three controls did nothing before.
- **«إعدادات التكامل»:** the Keycloak card names the sign-in page's button «الدخول الآلي برقم الــــ U» (it said «الدخول بالحساب المؤسسي»).
- **«طلبات الصلاحية»:** a moved applicant's request is described as the server handles it — moved, same number and history, to the new
  unit's route — with «إعادة توجيه الطلب إلى «…»»; it said the request «يُرفض ليقدّم طلباً جديداً».
- The guides «الصفحة الرئيسية» and «البت في طلبات الصلاحية» describe the new controls (OKF 37/0).
- **Tests:** `homeMapView.test.ts` 3/3, frontend 68 files and build, `screen-fixes.mjs` 10/10 in Edge on :8088 (no data changed).
''')
print('docs appended')
