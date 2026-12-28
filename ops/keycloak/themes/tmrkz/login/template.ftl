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
                <span class="tm-mark" aria-hidden="true">
                    <svg viewBox="90 37 420 420" width="88" height="88"><path d="M300,48 L466,128 V352 L300,446 L134,352 V128 Z" fill="var(--tz-mark-3, #FBF6EC)" stroke="var(--tz-mark-2, #B0874A)" stroke-width="12" stroke-linejoin="round"/><path d="M300,74 L444,143 V340 L300,421 L156,340 V143 Z" fill="none" stroke="var(--tz-mark-2, #B0874A)" stroke-width="3" opacity=".7"/><path d="M300,96 V398" stroke="var(--tz-mark-2, #B0874A)" stroke-width="3" opacity=".45"/><path d="M227,216 V244 M185,268 V252 a8,8 0 0 1 8,-8 H261 a8,8 0 0 1 8,8 V268 M227,244 V268" fill="none" stroke="var(--tz-mark-2, #B0874A)" stroke-width="7" stroke-linecap="round"/><rect x="200" y="170" width="54" height="48" rx="7" fill="var(--tz-mark-1, #6B4A2E)"/><path d="M213,204 L227,185 L241,204" fill="none" stroke="var(--tz-mark-3, #FBF6EC)" stroke-width="6" stroke-linecap="round" stroke-linejoin="round"/><rect x="168" y="266" width="34" height="34" rx="6" fill="var(--tz-mark-2, #B0874A)"/><rect x="210" y="266" width="34" height="34" rx="6" fill="var(--tz-mark-2, #B0874A)"/><rect x="252" y="266" width="34" height="34" rx="6" fill="var(--tz-mark-2, #B0874A)"/><path d="M179,333 H277" fill="none" stroke="var(--tz-mark-1, #6B4A2E)" stroke-width="8" stroke-linecap="round" stroke-dasharray="1 18.4"/><g fill="none" stroke="var(--tz-mark-1, #6B4A2E)" stroke-width="8" stroke-linecap="round"><path d="M346,296 C328,300 319,307 319,315 C319,329 343,337 373,337 C403,337 427,329 427,315 C427,307 418,300 400,296"/></g><path d="M373,300 C360,272 323,254 323,212 A50,50 0 1 1 423,212 C423,254 386,272 373,300 Z" fill="var(--tz-mark-2, #B0874A)"/><circle cx="373" cy="212" r="36" fill="var(--tz-mark-3, #FBF6EC)"/><path d="M373,189 L398,229 H380 L373,215 L366,229 H348 Z" fill="var(--tz-mark-1, #6B4A2E)" stroke="var(--tz-mark-1, #6B4A2E)" stroke-width="4" stroke-linejoin="round"/><ellipse cx="373" cy="314" rx="15" ry="5" fill="var(--tz-mark-1, #6B4A2E)"/></svg>
                </span>
                <span class="tm-word">TMRKZ</span>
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
