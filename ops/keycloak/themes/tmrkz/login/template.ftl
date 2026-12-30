<#macro registrationLayout bodyClass="" displayInfo=false displayMessage=true displayRequiredFields=false>
<!DOCTYPE html>
<html lang="ar" dir="rtl">
<head>
    <meta charset="utf-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <meta name="robots" content="noindex, nofollow">
    <meta name="color-scheme" content="light dark">
    <title>TMRKZ — تسجيل الدخول</title>
    <script src="${url.resourcesPath}/js/theme.js"></script>
    <#if properties.styles?has_content>
        <#list properties.styles?split(' ') as style>
            <link href="${url.resourcesPath}/${style}" rel="stylesheet"/>
        </#list>
    </#if>
    <#if properties.scripts?has_content>
        <#list properties.scripts?split(' ') as script>
            <script src="${url.resourcesPath}/${script}" defer></script>
        </#list>
    </#if>
</head>
<body class="tm ${bodyClass}">
<section class="tm-shell">
    <button type="button" class="theme-toggle" id="tm-theme" aria-label="الوضع الداكن أو الفاتح" title="الوضع الداكن أو الفاتح">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 3a9 9 0 1 0 0 18Z" fill="currentColor"/><circle cx="12" cy="12" r="9" fill="none" stroke="currentColor" stroke-width="2"/></svg>
    </button>
    <div class="tm-backdrop" aria-hidden="true"></div>
    <main class="tm-main">
        <div class="tm-card">
            <h1 class="tm-logo" id="tm-title">
                <span class="tm-mark" role="img" aria-label="تمركز TMRKZ">
                    <svg viewBox="100 34 400 740" width="124" height="229" aria-hidden="true"><g id="symbol"><path d="M300,48 L466,128 V352 L300,446 L134,352 V128 Z" fill="var(--tz-mark-3, #FBF6EC)" stroke="var(--tz-mark-2, #B0874A)" stroke-width="12" stroke-linejoin="round"/><path d="M300,74 L444,143 V340 L300,421 L156,340 V143 Z" fill="none" stroke="var(--tz-mark-2, #B0874A)" stroke-width="3" opacity=".7"/><path d="M300,96 V398" stroke="var(--tz-mark-2, #B0874A)" stroke-width="3" opacity=".45"/><path d="M227,216 V244 M185,268 V252 a8,8 0 0 1 8,-8 H261 a8,8 0 0 1 8,8 V268 M227,244 V268" fill="none" stroke="var(--tz-mark-2, #B0874A)" stroke-width="7" stroke-linecap="round"/><rect x="200" y="170" width="54" height="48" rx="7" fill="var(--tz-mark-1, #6B4A2E)"/><path d="M213,204 L227,185 L241,204" fill="none" stroke="var(--tz-mark-3, #FBF6EC)" stroke-width="6" stroke-linecap="round" stroke-linejoin="round"/><rect x="168" y="266" width="34" height="34" rx="6" fill="var(--tz-mark-2, #B0874A)"/><rect x="210" y="266" width="34" height="34" rx="6" fill="var(--tz-mark-2, #B0874A)"/><rect x="252" y="266" width="34" height="34" rx="6" fill="var(--tz-mark-2, #B0874A)"/><path d="M179,333 H277" fill="none" stroke="var(--tz-mark-1, #6B4A2E)" stroke-width="8" stroke-linecap="round" stroke-dasharray="1 18.4"/><g fill="none" stroke="var(--tz-mark-1, #6B4A2E)" stroke-width="8" stroke-linecap="round"><path d="M346,296 C328,300 319,307 319,315 C319,329 343,337 373,337 C403,337 427,329 427,315 C427,307 418,300 400,296"/></g><path d="M373,300 C360,272 323,254 323,212 A50,50 0 1 1 423,212 C423,254 386,272 373,300 Z" fill="var(--tz-mark-2, #B0874A)"/><circle cx="373" cy="212" r="36" fill="var(--tz-mark-3, #FBF6EC)"/><path d="M373,189 L398,229 H380 L373,215 L366,229 H348 Z" fill="var(--tz-mark-1, #6B4A2E)" stroke="var(--tz-mark-1, #6B4A2E)" stroke-width="4" stroke-linejoin="round"/><ellipse cx="373" cy="314" rx="15" ry="5" fill="var(--tz-mark-1, #6B4A2E)"/></g><path id="arabic-wordmark" d="M151.43 610V592.6H170.78V610ZM122.33 647.2Q120.38 647.2 118.12 647.05Q115.88 646.9 113.47 646.6L114.22 629.5Q116.62 629.65 118.8 629.8Q120.97 629.95 122.03 629.95Q127.88 629.95 131.4 625.3Q134.93 620.65 134.93 612.25V534.7H155.03V612.25Q155.03 622.45 150.9 630.4Q146.78 638.35 139.43 642.78Q132.07 647.2 122.33 647.2ZM170.78 610V592.6Q171.68 592.6 172.2 593.2Q172.72 593.8 173.1 595Q173.47 596.2 173.62 597.78Q173.78 599.35 173.78 601.3Q173.78 603.25 173.62 604.9Q173.47 606.55 173.1 607.67Q172.72 608.8 172.2 609.4Q171.68 610 170.78 610ZM134.93 520.9V503.8H155.03V520.9Z M170.78 610V592.6H246.07L239.48 598V577.6Q239.48 569.8 237.83 565.15Q236.18 560.5 232.8 558.4Q229.43 556.3 224.32 556.3H191.47L179.03 538.3L186.68 523.9Q188.03 521.35 189.68 518.35Q191.33 515.35 194.03 511.15Q196.72 506.95 200.93 500.65L217.72 510.1Q213.82 515.95 211.43 519.78Q209.03 523.6 207.38 526.45Q205.72 529.3 204.38 532.15L198.38 543.4L195.38 538.9H224.32Q233.93 538.9 240.68 542.05Q247.43 545.2 251.55 550.75Q255.68 556.3 257.62 563.2Q259.57 570.1 259.57 577.6V610ZM170.78 610Q169.88 610 169.35 609.4Q168.83 608.8 168.45 607.67Q168.08 606.55 167.93 604.9Q167.78 603.25 167.78 601.3Q167.78 598.6 168.07 596.73Q168.38 594.85 169.05 593.73Q169.72 592.6 170.78 592.6Z M304.73 610V592.6H324.07V610ZM275.62 647.2Q273.68 647.2 271.43 647.05Q269.18 646.9 266.78 646.6L267.53 629.5Q269.93 629.65 272.1 629.8Q274.28 629.95 275.32 629.95Q281.18 629.95 284.7 625.3Q288.23 620.65 288.23 612.25V534.7H308.32V612.25Q308.32 622.45 304.2 630.4Q300.07 638.35 292.73 642.78Q285.38 647.2 275.62 647.2ZM324.07 610V592.6Q324.98 592.6 325.5 593.2Q326.03 593.8 326.4 595Q326.78 596.2 326.93 597.78Q327.07 599.35 327.07 601.3Q327.07 603.25 326.93 604.9Q326.78 606.55 326.4 607.67Q326.03 608.8 325.5 609.4Q324.98 610 324.07 610Z M412.72 610V592.6H428.62V610ZM324.07 610Q323.18 610 322.65 609.4Q322.12 608.8 321.75 607.67Q321.38 606.55 321.23 604.9Q321.07 603.25 321.07 601.3Q321.07 598.6 321.38 596.73Q321.68 594.85 322.35 593.73Q323.02 592.6 324.07 592.6ZM324.07 610V592.6H401.92L392.77 600.4V572.8Q392.77 564.7 390.97 560.12Q389.17 555.55 384.75 553.67Q380.32 551.8 372.52 551.8Q366.38 551.8 360.45 552.62Q354.52 553.45 351.22 554.8L363.68 543.1Q362.77 546.55 361.95 551.8Q361.12 557.05 360.52 562.97Q359.93 568.9 359.93 574.6Q359.93 579.85 360.45 585.55Q360.97 591.25 361.65 595.6Q362.32 599.95 362.77 601.6L343.72 606.85Q343.12 604.75 342.23 599.95Q341.32 595.15 340.65 588.55Q339.97 581.95 339.97 574.6Q339.97 567.1 340.72 560.12Q341.47 553.15 342.45 547.52Q343.43 541.9 344.32 538.45Q347.93 537.1 355.57 535.75Q363.22 534.4 372.52 534.4Q386.02 534.4 394.95 538.15Q403.88 541.9 408.3 550.3Q412.72 558.7 412.72 572.95V610ZM428.62 610V592.6Q429.38 592.6 429.98 593.2Q430.57 593.8 430.88 595Q431.17 596.2 431.4 597.78Q431.62 599.35 431.62 601.3Q431.62 603.25 431.4 604.9Q431.17 606.55 430.88 607.67Q430.57 608.8 429.98 609.4Q429.38 610 428.62 610Z M428.62 610V592.6H464.18L452.48 602.35V534.7H472.43V610ZM428.62 610Q427.73 610 427.2 609.4Q426.68 608.8 426.3 607.67Q425.93 606.55 425.77 604.9Q425.62 603.25 425.62 601.3Q425.62 598.6 425.93 596.73Q426.23 594.85 426.9 593.73Q427.57 592.6 428.62 592.6ZM439.28 520.9V503.8H458.62V520.9ZM466.57 520.9V503.8H485.93V520.9Z" fill="var(--tz-mark-ink, #1E1813)"/><g id="divider" fill="var(--tz-mark-2, #B0874A)"><path d="M116.6,680 H284 M316,680 H483.4" stroke="var(--tz-mark-2, #B0874A)" stroke-width="3"/><path d="M300,672 l8,8 -8,8 -8,-8 z"/></g><path id="latin-wordmark" d="M173.4 758V727.8H163.25V723.55H188.25V727.8H178.2V758Z M222.75 758V723.55H231.05L239.9 750.85L248.7 723.55H257.05V758H252.25V729.05H251.55L242.4 756.85H237.4L228.3 729.05H227.55V758Z M294.85 758V723.55H307.85Q311.65 723.55 314.2 724.65Q316.75 725.75 318.02 728.1Q319.3 730.45 319.3 734.25Q319.3 738 317.82 740.6Q316.35 743.2 313.25 744.25L319.55 758H314.3L308.65 745.3H299.65V758ZM299.65 741.25H307.9Q310.3 741.25 311.73 740.35Q313.15 739.45 313.75 737.88Q314.35 736.3 314.35 734.3Q314.35 730.95 312.77 729.3Q311.2 727.65 307.85 727.65H299.65Z M355.65 758V723.55H360.45V739.1L365.75 738.95L373.9 723.55H379.25L369.95 740.8L379.8 758H374.3L365.8 743.25L360.45 743.4V758Z M412.45 758.05V753.05L429.6 728.75V727.75H412.45V723.55H435.4V728.65L418.25 752.85V753.85H435.4V758.05Z" fill="var(--tz-mark-latin, #6B4A2E)"/></svg>
                </span>
            </h1>
            <p class="tm-sub"><#nested "header"></p>
            <span class="tm-rule" aria-hidden="true"></span>
            <div class="tm-messages" role="status" aria-live="polite">
                <#if displayMessage && message?has_content && (message.type != 'warning' || !isAppInitiatedAction??)>
                    <div class="tm-alert tm-alert-${message.type}">
                        <span class="tm-alert-icon" aria-hidden="true"><svg viewBox="0 0 24 24" width="18" height="18"><circle cx="12" cy="12" r="10" fill="currentColor" opacity=".16"/><path d="M12 7v6m0 3.5v.5" stroke="currentColor" stroke-width="2.2" stroke-linecap="round"/></svg></span>
                        <span>${kcSanitize(message.summary)?no_esc}</span>
                    </div>
                </#if>
            </div>
            <#nested "form">
            <p class="tm-foot"><#nested "info"></p>
        </div>
    </main>
    <aside class="tm-board" aria-label="إرشادات الدخول">
        <header class="tm-board-head">
            <strong>إرشادات الدخول</strong>
            <small>نظام المواقع والمرافق والإجراءات الإدارية</small>
        </header>
        <article class="tm-note">
            <span class="tm-note-meta">الحساب</span>
            <b>استخدم حسابك في الدليل المؤسسي</b>
            <p>اسم المستخدم وكلمة المرور نفسها المستخدمة في أجهزة العمل. يتحقق منها الدليل المؤسسي، ولا يحفظها النظام.</p>
        </article>
        <article class="tm-note">
            <span class="tm-note-meta">الصلاحيات</span>
            <b>الصلاحيات من جهتك</b>
            <p>تُمنح الصلاحيات وفق انتمائك الوظيفي والمسؤوليات المعتمدة، ولا تُمنح بمجرد امتلاك حساب.</p>
        </article>
        <article class="tm-note">
            <span class="tm-note-meta">الحماية</span>
            <b>حماية الحساب</b>
            <p>يُوقف الدخول مؤقتاً بعد محاولات خاطئة متكررة. لا تشارك كلمة المرور، وسجّل الخروج عند الانتهاء.</p>
        </article>
        <footer class="tm-board-foot">التشغيل داخل الشبكة الداخلية فقط</footer>
    </aside>
</section>
</body>
</html>
</#macro>
