import json
J=[]
def j(name, who, addr, steps='', vals='', secs=55, skip='خروج', **x):
    J.append(dict(name=name, env=dict(WHO=who, ADDR=addr, STEPS=steps, VALS=vals, SECS=str(secs), SKIP=skip, **x)))
A='p14.admin'; S=' ;; '
U=lambda u: f".aw-find input:={u} ;; 1300 ;; .aw-hits [role=option] ;; [data-testid=aw-matrix] ;; 800"
M='القيادة الرئيسية أ'
ROW=U(M)+" ;; input[aria-label='بحث داخل الوحدة المحددة']:=p10 ;; 1500 ;; [data-testid=aw-details] ;; [data-testid=aw-edit-roles]"
j('h-perm-edit',A,'#permissions',ROW+" ;; [data-testid=permission-edit]")
j('h-perm-edit2',A,'#permissions',ROW+" ;; [data-testid=permission-edit] ;; [data-testid=permission-unit-change] ;; [data-testid=permission-tree] input:=قسم الحركة أ ;; 1300 ;; [data-testid=permission-tree] [data-found=match] ;; [data-testid=permission-reason]:=تغيير النطاق")
j('h-fresh',A,'#permissions',U(M)+" ;; [data-testid=add-user] ;; [data-testid=add-user-new]",'fresh-id|رقم المستخدم:=p16.branch')
j('h-hit',A,'#permissions',U(M)+" ;; [data-testid=add-user] ;; [data-testid=add-user-search]:=المعتمد ;; key:Enter ;; 1500",'رقم:=المعتمد')
j('h-hit2',A,'#permissions',U(M)+" ;; [data-testid=add-user] ;; [data-testid=add-user-search]:=p16.branch ;; key:Enter ;; 1500",'رقم:=p16.branch')
j('h-mgr',A,'#permissions',U(M)+" ;; [data-testid=add-manager] ;; [data-testid=manager-search]:=المعتمد ;; key:Enter ;; 1500",'بحث:=المعتمد')
j('h-mgr-edit',A,'#permissions',U(M)+" ;; [data-testid=aw-matrix] ;; button:text-is('تعديل')")
j('h-account',A,'#permissions',U(M)+" ;; input[aria-label='بحث داخل الوحدة المحددة']:=p15 ;; 1500 ;; [data-testid=aw-details] ;; button:has-text('الحساب')")
j('h-routing',A,'#permissions',U(M)+" ;; .aw-routing button:has-text('أضف')",'بحث:=إدارة ب1')
j('h-pager',A,'#permissions',U('الخدمات المشتركة'))
j('h-audit-tab',A,'#permissions',U(M)+" ;; [role=tab]:has-text('السجل')")
j('h-permit-tab',A,'#permissions',U(M)+" ;; [role=tab]:has-text('تصاريح')",'بحث|hit|الشخص:=p12')
j('h-grants',A,'#permissions/grants',".browse-panel input:=القيادة الرئيسية أ ;; 1300 ;; .browse-panel [data-found=match]",'بحث:=إدارة')
j('h-explain',A,'#permissions/explain',"main input:=p08 ;; 1500 ;; main [role=option], main li button",'بحث:=خدمات')
j('h-identity',A,'#permissions/identity','','ابحث:=p15')
j('h-policy',A,'#permissions/policy')
SET='#settings'
j('h-env',A,SET,"file:[data-testid=env-file]:=ops/test-env/.generated/trial.env",KEEP='tmrkz.settings.group=identity')
j('h-rules',A,'#forms',"button:has-text('قواعد')")
j('h-form',A,'#forms')
j('h-org',A,'#org'); j('h-support','t.requester','#support','','وصف|تفاصيل:=لا تفتح القائمة عند الضغط عليها'); j('h-support2',A,'#supportConsole')
j('h-audit',A,'#audit'); j('h-home-p05','p05.req','#home'); j('h-home-t','t.facilities','#home')
j('h-board','p05.req','#restationing',"[data-testid=board-more] ;; [data-testid=board-units]"); j('h-board9','p09.fin','#restationing')
j('h-wizard','t.requester','#requests',"button:has-text('طلب جديد')",'موضوع|عنوان:=اجتماع'); j('h-review','t.facilities','#review')
j('h-areas','p05.req','#restationing/new?purpose=DEPLOYMENT_AREAS','[data-camp-pick]','',MAP='1'); j('h-restat','p05.req','#restationing/new?purpose=RESTATIONING','[data-camp-pick]','',MAP='1')
j('h-setup','p04.sites','#siteSetup','[data-site]'); j('h-sites',A,'#sites'); j('h-posture','p12.view','#posture')
j('h-maplib',A,SET,KEEP='tmrkz.settings.group=maps',PDF='tests/acceptance/scenario/files/report.pdf'); j('h-trial',A,'#stationingPolicy'); j('h-hub',A,'#requestHealth')
for g in ['general','identity','admins','hr','data','security','maintenance']: j('h-set-'+g,A,SET,'','سبب:=تجربة شاملة',KEEP='tmrkz.settings.group='+g,XLSX='tests/acceptance/scenario/files/table.xlsx')
json.dump(J,open('tests/acceptance/coverage/jobs3.json','w',encoding='utf8'),ensure_ascii=False)
