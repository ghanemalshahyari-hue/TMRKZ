# Scenario data on the home PC — 29 Nov 2026

The owner continued the Mac scenario (`../scenario-mac-20261129/`) on the home PC :8088 and asked for scenario data across the
map: «different units, different levels … re-stationing with main and sub deployment areas … build main stationing areas».
Every person and unit is fictional (the Oracle sandbox `HR_AI`). No password is in this folder.

## What was built (`state.json`)

| Level | Unit | Camp | Request | Requester | Decides first («معتمد عمليات الوحدة») |
| --- | --- | --- | --- | --- | --- |
| 5 | محطة الدعم | S-0003 with its areas | RS-2026-0046 إعادة تمركز | `jasem.shamsi16865` | `humaid.breiki57850` (مجموعة المشاريع) |
| 6 | إدارة العمليات | S-0004 | RS-2026-0047 مناطق انتشار | `eisa.ahbabi13280` | `hamdan.ghafli50664` (شعبة الأرشيف ٧) |
| 7 | قسم المختبرات | S-0005 with its areas | RS-2026-0048 إعادة تمركز | `ahmed.junaibi10785` | `badr.ahbabi78170` (ورشة الإسكان) |
| 8 | جناح التفتيش | S-0006 | RS-2026-0049 مناطق انتشار | `saif.alali9515` | `jasem.zaabi53356` (مديرية الهندسة ٢) |
| 9 | وحدة التدريب | S-0007 with its areas | RS-2026-0050 إعادة تمركز | `rashed.alali7926` | `abdulla.khyeli201371` (مكتب الذخيرة) |
| 10 | مجموعة الإنقاذ ٧ | S-0008 | RS-2026-0051 مناطق انتشار | `ahmed.zaabi8006` | `ali.hosani89637` (ورشة الأرصاد) |
| 11 | فصيل المالية | S-0009 with its areas | RS-2026-0052 إعادة تمركز | `humaid.mansouri10322` | `maryam.ameri80926` (فرع الطاقة) |
| 12 | جناح الشؤون الإدارية | S-0010 | RS-2026-0053 مناطق انتشار | `tariq.kaabi2914` | `majid.marzouqi105021` (مركز الأمن) |

- Each unit is under a different main unit that holds an access manager and an operations approver (`../scenario-mac-20261129/mains-plan.json`).
- Each requester is one of the unit's own people from the directory, added by user ID with «مقدم الطلب» over the unit.
- Camps «معسكر <unit>» (about 0.33 km², drawn) with the unit's initial stationing; four also with their main and sub areas.
- A «إعادة تمركز» goes to a new camp about 25 km east with its own areas; a «مناطق انتشار» brings both areas; every distance in range.
- Areas are ready circles, ellipses, squares and rectangles (to try correcting a shape the way it was built, ADR-121).
- Final approvers over everything: `badr.habsi112` (محطة المساحة, level 9) and `eisa.shamsi40024` (فصيل المالية ١, level 10).
- «الجهات الرئيسية للعلم»: «محطة التقنية ٩» with the units under it (`eisa.tunaiji43346`, `abdulla.ghafli170474` receive copies).

## Scripts

`scripts/pick.mjs` chose the units and requesters (from an export of the units and the Oracle people's export); `scripts/build.mjs`
built the camps and requests through the application's API, as its screens send them (`developer` adds and grants, `admin`
sets up the camps, each requester creates, checks and sends). They are the record of how it was done; running them again
needs the same exports in `SCN_WORK`.
