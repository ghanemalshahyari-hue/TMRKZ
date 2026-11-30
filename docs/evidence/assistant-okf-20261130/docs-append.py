# Appends ADR-130, its traceability rows and the status entry (30 Nov 2026). Run once from the repository root:
#   python -I docs/evidence/assistant-okf-20261130/docs-append.py
import io


def append(path, text):
    s = io.open(path, encoding='utf-8', newline='').read().rstrip('\r\n')
    io.open(path, 'w', encoding='utf-8', newline='').write(s + '\n' + text)


append('docs/ARCHITECTURE_DECISIONS.md', '''
## ADR-130 «المساعد الذكي» answers only through the model, only from a current «دليل تمركز» (30 Nov 2026)

**Owner (30 Nov).** «you didn't remove the already programmed AI responses — it should only respond from OKF only, so remove that one
and apply actual OKF, actual AI».

**Finding.** The model (qwen2.5:7b on this PC) was answering, but three things were written in the code: the instruction to reply
«لم أجد إجابة موثقة في دليل تمركز.» word for word, three suggested questions in the dock, and a reply text for a question no document
matched (the search required most of a question's words in one document, so most questions never reached the model). The bundle itself
held 12 documents of 11 Nov, several of them stale.

**Decision.**
- *Only the model replies.* The instructions fix no sentence: the model answers from the attached documents only, adds no general steps,
  starts from the closest document, and when the guide does not cover a question says so in its own words and names the closest guides.
  Without the model (off, unreachable, busy) there is no reply — the dock shows the model's state as a notice («لا إجابة: …») with the
  closest guides.
- *Only OKF.* `KnowledgeService.rank` gives the assistant the three closest documents of the bundle, best first (a question's words and
  their common forms: present-tense prefix, feminine and plural endings), then the current screen's guides and the overview
  `tmrkz://okf/concept/overview` when fewer than two match; at most three documents of at most 1,800 characters each, so a 7B model
  answers in time. The dock's suggestions are the titles of the guides of the current screen (`/help/index`), not questions in the code.
- *The actual OKF.* «دليل تمركز» rewritten from the code, the ADRs and STATUS: 37 documents (concept, how-to, reference,
  troubleshooting) covering every top-bar entry, the requests and approvals, sites, units, access, administration, updates, start fresh,
  support, notifications, the map and the empty-screen panel; manifest rebuilt and validated by `ops/knowledge/okf.py`.

**Evidence.** `AssistantServiceTest` 3/3 (AI-3: a question no guide matches still reaches the model with the screen's guide and the
overview; «أحذف وحدة» finds «البدء من جديد»), `KnowledgeServiceTest` 3/3; `ops/knowledge/okf.py validate` 37 documents, 0 problems;
`tests/acceptance/assistant-okf.mjs` with the real model on :8088: 18/18 (suggestions are guide titles; six questions answered by the
model from tmrkz://okf documents only, none with a sentence from the code); `docs/evidence/assistant-okf-20261130/`.
''')

append('docs/TRACEABILITY.md', '''| SCN-ASSISTANT-MODEL-ONLY (ADR-130, owner 30 Nov 2026) | No reply written in the code: the instructions fix no sentence, the dock's suggestions are guide titles, no model = a state notice, not a reply (`AssistantService.SYSTEM`, `FloatingAssist.tsx`) | `AssistantServiceTest.alwaysTheModelFromTheGuide`; `assistant-okf.mjs` (real model on :8088) |
| SCN-ASSISTANT-OKF-ONLY (ADR-130) | The model reads only «دليل تمركز»: three closest documents (word forms), the screen's guides and the overview when few match (`KnowledgeService.rank`, `forms`) | `AssistantServiceTest`; `KnowledgeServiceTest`; `assistant-okf.mjs` |
| SCN-OKF-CURRENT (ADR-130) | «دليل تمركز» = 37 current documents of the whole app, manifest pinned (`backend/src/main/resources/okf/`, `ops/knowledge/okf.py`) | `okf.py validate` 37/0; `KnowledgeServiceTest.searchRealBundle` |
''')

append('docs/STATUS.md', '''
## «المساعد الذكي» only through the model, only from a current «دليل تمركز» (30 Nov 2026; owner; ADR-130)
- **Removed from the code:** the fixed reply «لم أجد إجابة موثقة في دليل تمركز.», the three suggested questions, and the reply given when
  no document matched (most questions never reached the model). Without the model the dock shows its state, not a reply.
- **OKF:** 37 documents written from the code and ADRs (were 12 of 11 Nov); the model reads the three closest, the screen's guides and
  the overview when few match. The empty-site hint now names «＋ موقع جديد».
- **Tests:** `AssistantServiceTest` 3/3, `KnowledgeServiceTest` 3/3, `okf.py validate` 37/0, frontend 472/472 and build,
  `assistant-okf.mjs` 18/18 with qwen2.5:7b on :8088 (answers in 15–60 s on this PC; the timeout is set in «إعدادات التكامل ← المساعد
  الذكي»).
- **The VM:** answers need a model server reachable from the VM, set in «إعدادات التكامل ← المساعد الذكي» (server, model, key). This PC
  uses Ollama with qwen2.5:7b; without one the dock says the model is off.
- **Open, found while writing the guides:** «طلبات الصلاحية» says a person who moved units «يُرفض ليقدّم طلباً جديداً», while the server
  reroutes the same request to the new unit; the Keycloak card calls the sign-in button «الدخول بالحساب المؤسسي» while the sign-in page says
  «الدخول الآلي برقم الــــ U»; the home map's «طبقات» and «الفلاتر» buttons do nothing.
''')
print('docs appended')
