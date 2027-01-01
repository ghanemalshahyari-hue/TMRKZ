import json
J=[]
def j(name, who, addr, steps='', vals='', secs=55, skip='خروج', **x):
    J.append(dict(name=name, env=dict(WHO=who, ADDR=addr, STEPS=steps, VALS=vals, SECS=str(secs), SKIP=skip, **x)))
A='p14.admin'; L='[data-testid=permissions-dialog]'
U=".aw-find input:=القيادة الرئيسية ب ;; 1200 ;; .aw-hits [role=option] ;; [data-testid=aw-matrix]"
PV="بحث|الاسم أو الرقم|رقم المستخدم:=p0"
ROW=U+" ;; input[aria-label='بحث داخل الوحدة المحددة']:=p05 ;; 1500 ;; [data-testid=aw-details] ;; [data-testid=aw-edit-roles]"
j('g-perm-edit',A,'#permissions',ROW+" ;; [data-testid=permission-edit]",PV)
j('g-perm-add',A,'#permissions',ROW+" ;; [data-testid=permission-add]",PV)
j('g-manager-hit',A,'#permissions',U+" ;; [data-testid=add-manager] ;; dialog input:=p06 ;; dialog button:has-text('بحث')","hit|بحث:=p06")
j('g-adduser-hit',A,'#permissions',U+" ;; [data-testid=add-user] ;; [data-testid=add-user-search]:=p03 ;; dialog button:text-is('بحث')","search|رقم:=p03")
j('g-grants',A,'#permissions/grants',".browse-panel input:=القيادة الرئيسية ب ;; 1500 ;; .browse-panel button:has-text('القيادة الرئيسية ب') ;; text:منحة جديدة","بحث|الشخص:=p03")
j('g-bulk',A,'#permissions',U+" ;; input[aria-label='تحديد كل الصفوف'] ;; select[aria-label='الصلاحية']:=1 ;; text:إضافة صلاحية")
j('g-site-admin',A,'#siteSetup','', 'بحث:=شعبة أ2',MAP='1')
j('g-site-new',A,'#siteSetup',"[data-testid=new-site], text:/موقع جديد/",'بحث:=شعبة أ2',MAP='1')
j('g-home-map',A,'#home',"at:56.10050,24.89700"); j('g-home-map2','p05.req','#home',"at:56.06025,24.86025")
j('g-posture-map',A,'#posture',"at:56.06025,24.86025"); j('g-posture-map2','p08.ops','#posture',"at:56.03075,24.84")
j('g-ph-home','p05.req','#home',PHONE='1'); j('g-ph-posture','p08.ops','#posture',PHONE='1'); j('g-ph-req','p05.req','#restationing',PHONE='1'); j('g-ph-sites',A,'#stationing',PHONE='1'); j('g-ph-setup',A,'#siteSetup',PHONE='1'); j('g-ph-perm',A,'#permissions',U,PHONE='1')
j('g-areas','p05.req','#restationing/new?purpose=DEPLOYMENT_AREAS','','بحث:=شعبة',MAP='1'); j('g-restat','p05.req','#restationing/new?purpose=RESTATIONING','','بحث:=شعبة',MAP='1')
j('g-legacy','p05.req','#restationing/new?purpose=SITE_REGISTRATION','','بحث:=شعبة',MAP='1'); j('g-legacy2',A,'#restationing/new?purpose=INITIAL_STATIONING','','بحث:=شعبة',MAP='1')
j('g-book','p05.req','#requests',"text:طلب مرفق جديد"); j('g-book2',A,'#requests',"text:طلب مرفق جديد")
j('g-review',A,'#review'); j('g-access-ask','p12.view','#requestAccess'); j('g-access-in','p02.access','#accessInbox?tab=all')
json.dump(J,open('tests/acceptance/coverage/jobs2.json','w',encoding='utf8'),ensure_ascii=False)
