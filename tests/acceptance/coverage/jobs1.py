import json
J=[]
def j(name, who, addr, steps='', vals='', secs=55, skip='خروج'):
    J.append(dict(name=name, env=dict(WHO=who, ADDR=addr, STEPS=steps, VALS=vals, SECS=str(secs), SKIP=skip)))
A='p14.admin'
U=".aw-find input:=القيادة الرئيسية ب ;; 1200 ;; .aw-hits [role=option] ;; [data-testid=aw-matrix]"
PV="بحث|الاسم أو الرقم|رقم المستخدم:=p0"
j('unit-open',A,'#permissions',U,PV)
j('unit-adduser',A,'#permissions',U+" ;; [data-testid=add-user]",PV)
j('unit-adduser-new',A,'#permissions',U+" ;; [data-testid=add-user] ;; [data-testid=add-user-search]:=U77001 ;; text:/بحث/",PV)
j('unit-roles',A,'#permissions',U+" ;; [data-testid=aw-details] ;; [data-testid=aw-edit-roles]",PV)
j('unit-manager',A,'#permissions',U+" ;; [data-testid=add-manager]","بحث|hit|الاسم:=p0")
j('unit-pick',A,'#permissions',U+" ;; .aw-matrix tbody input[type=checkbox]",PV)
for t in ['policy','grants','explain','service','identity','tasks']: j('perm-'+t,A,'#permissions/'+t,'','بحث:=p0')
j('grants-new',A,'#permissions/grants',".access-tree input, main input[type=search]:=القيادة الرئيسية ب ;; main [role=treeitem] button, main [role=option] ;; text:منحة جديدة")
j('offer',A,'#permissions/policy','[data-testid=access-offer]')
j('site-reg','p04.sites','#restationing/new?purpose=SITE_REGISTRATION')
j('audit2',A,'#audit'); j('docs-off',A,'#support')
json.dump(J,open('tests/acceptance/coverage/jobs1.json','w',encoding='utf8'),ensure_ascii=False)
