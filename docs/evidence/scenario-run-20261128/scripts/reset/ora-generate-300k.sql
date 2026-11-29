-- Oracle sandbox (mover-oracle-hr, FREEPDB1), schema HR_AI — owner, 28 Nov 2026: replace the 100,000 synthetic people with
-- 300,000 new synthetic people placed at random on the same 74 units, with varied data, so TMRKZ can be tested end to end.
-- Fictional data only. The previous people and medical exemptions are kept as *_BAK_20261128 copies. Repeatable (fixed seed).
whenever sqlerror exit 1
set serveroutput on size unlimited feedback off
alter session set container=FREEPDB1;

declare n int;
begin
  select count(*) into n from dba_tables where owner = 'HR_AI' and table_name = 'HR_EMPLOYEES_T_BAK_20261128';
  if n = 0 then execute immediate 'create table HR_AI.HR_EMPLOYEES_T_BAK_20261128 as select * from HR_AI.HR_EMPLOYEES_T'; end if;
  select count(*) into n from dba_tables where owner = 'HR_AI' and table_name = 'HR_MED_EXEMPTIONS_T_BAK_20261128';
  if n = 0 then execute immediate 'create table HR_AI.HR_MED_EXEMPTIONS_T_BAK_20261128 as select * from HR_AI.HR_MED_EXEMPTIONS_T'; end if;
end;
/

declare
  type t_v is table of nvarchar2(300);
  type t_s is table of varchar2(100);
  type t_n is table of number;
  m_ar t_v := t_v(N'محمد', N'أحمد', N'علي', N'خالد', N'سعيد', N'راشد', N'حمد', N'سالم', N'عبدالله', N'سيف', N'ماجد', N'منصور',
                   N'سلطان', N'زايد', N'حمدان', N'عيسى', N'يوسف', N'إبراهيم', N'عمر', N'حسن', N'جاسم', N'مطر', N'هزاع', N'طارق',
                   N'فهد', N'ناصر', N'بدر', N'غانم', N'عبيد', N'جمعة', N'درويش', N'صقر', N'مبارك', N'عادل', N'حميد', N'سعود',
                   N'فيصل', N'ذياب', N'حارب', N'مروان');
  m_en t_s := t_s('mohammed', 'ahmed', 'ali', 'khalid', 'saeed', 'rashed', 'hamad', 'salem', 'abdulla', 'saif', 'majid', 'mansoor',
                  'sultan', 'zayed', 'hamdan', 'eisa', 'yousef', 'ibrahim', 'omar', 'hassan', 'jasem', 'matar', 'hazza', 'tariq',
                  'fahad', 'nasser', 'badr', 'ghanem', 'obaid', 'juma', 'darwish', 'saqer', 'mubarak', 'adel', 'humaid', 'saud',
                  'faisal', 'thiab', 'hareb', 'marwan');
  f_ar t_v := t_v(N'فاطمة', N'مريم', N'عائشة', N'شما', N'موزة', N'حصة', N'نورة', N'سارة', N'ميثاء', N'عفراء', N'لطيفة', N'آمنة',
                   N'خلود', N'روضة', N'شيخة');
  f_en t_s := t_s('fatima', 'maryam', 'aisha', 'shamma', 'moza', 'hessa', 'noura', 'sara', 'maitha', 'afra', 'latifa', 'amna',
                  'kholoud', 'rawda', 'sheikha');
  fam_ar t_v := t_v(N'الحمادي', N'المزروعي', N'الكندي', N'الظاهري', N'العتيبي', N'الغفلي', N'الطنيجي', N'الرميثي', N'النقبي',
                     N'الكعبي', N'الزعابي', N'الكتبي', N'المرر', N'الدرمكي', N'الجنيبي', N'المهيري', N'الشامسي', N'السويدي',
                     N'الفلاسي', N'المنصوري', N'البلوشي', N'العامري', N'الهاملي', N'القبيسي', N'المرزوقي', N'النعيمي', N'الشحي',
                     N'الحوسني', N'العلي', N'البادي', N'اليماحي', N'الساعدي', N'الخييلي', N'المحيربي', N'البريكي', N'الحبسي',
                     N'الريسي', N'الأحبابي', N'الدهماني', N'الشريفي');
  fam_en t_s := t_s('hammadi', 'mazrouei', 'kindi', 'dhaheri', 'otaibi', 'ghafli', 'tunaiji', 'rumaithi', 'naqbi',
                    'kaabi', 'zaabi', 'ketbi', 'marar', 'dermaki', 'junaibi', 'muhairi', 'shamsi', 'suwaidi',
                    'falasi', 'mansouri', 'balooshi', 'ameri', 'hameli', 'qubaisi', 'marzouqi', 'nuaimi', 'shehhi',
                    'hosani', 'alali', 'badi', 'yammahi', 'saadi', 'khyeli', 'muhairbi', 'breiki', 'habsi',
                    'raisi', 'ahbabi', 'dhahmani', 'sharifi');
  -- grades: id, name, cumulative share (officers 25 %, enlisted 72 %, civilians 3 %)
  g_id t_n := t_n(100, 101, 102, 103, 104, 105, 106, 107, 200, 201, 202, 203, 204, 205, 206, 207, 300, 301);
  g_nm t_v := t_v(N'ملازم', N'ملازم أول', N'نقيب', N'رائد', N'مقدم', N'عقيد', N'عميد', N'لواء', N'جندي', N'جندي أول', N'عريف',
                   N'وكيل عريف', N'رقيب', N'رقيب أول', N'وكيل', N'وكيل أول', N'موظف', N'موظف أول');
  g_cum t_n := t_n(4, 8, 12, 16, 19, 22, 24, 25, 35, 45, 55, 63, 73, 82, 90, 97, 99, 100);
  ext t_v := t_v(N'جهة حكومية اتحادية', N'هيئة محلية', N'جهة شريكة', N'مؤسسة تدريبية', N'مركز وطني');
  diag t_v := t_v(N'التواء في الكاحل', N'نزلة برد شديدة', N'آلام أسفل الظهر', N'كسر في اليد', N'عملية جراحية بسيطة',
                   N'إصابة في الركبة', N'التهاب في الحلق', N'إرهاق حراري');
  -- units, by position in the list; the unit's index by its ID
  u_id t_n; u_parent t_n; u_level t_n; u_dir t_n; u_name t_v; u_path t_v; u_w t_n;
  type t_ix is table of pls_integer index by pls_integer;
  u_at t_ix;
  w_total number := 0;
  j_id t_n; j_name t_v; pos t_v; x_type t_n; x_desc t_v; x_src t_n; x_srcd t_v;
  type t_rows is table of HR_AI.HR_EMPLOYEES_T%rowtype index by pls_integer;
  rws t_rows; k pls_integer := 0;
  r HR_AI.HR_EMPLOYEES_T%rowtype;
  blank HR_AI.HR_EMPLOYEES_T%rowtype;
  pid number; ti pls_integer; si pls_integer; di pls_integer; d0 date; nd pls_integer;
  ui pls_integer; ai pls_integer; gi pls_integer; v number; fe pls_integer; fa pls_integer; cmd boolean;
  total pls_integer := 0; with_user pls_integer := 0;

  function rnd(n pls_integer) return pls_integer is begin return trunc(dbms_random.value(1, n + 1)); end;
  function pick_unit return pls_integer is
    x number := dbms_random.value(0, w_total); acc number := 0;
  begin
    for i in 1 .. u_id.count loop acc := acc + u_w(i); if x < acc then return i; end if; end loop;
    return u_id.count;
  end;
  function phone(prefix varchar2) return varchar2 is
  begin return prefix || substr('024568', rnd(6), 1) || lpad(trunc(dbms_random.value(0, 10000000)), 7, '0'); end;
  procedure flush is
  begin
    if k > 0 then forall i in 1 .. k insert into HR_AI.HR_EMPLOYEES_T values rws(i); end if;
    rws.delete; k := 0;
  end;
begin
  dbms_random.seed(20261128);
  select id, main_unit_id, unt_level, director_pos_id, name, unit_path, case when has_son = 0 then 4 else 1 end
    bulk collect into u_id, u_parent, u_level, u_dir, u_name, u_path, u_w from HR_AI.HR_UNITS_T order by id;
  for i in 1 .. u_id.count loop u_at(u_id(i)) := i; w_total := w_total + u_w(i); end loop;
  select job_id, max(job_name) bulk collect into j_id, j_name from HR_AI.HR_EMPLOYEES_T_BAK_20261128 group by job_id order by job_id;
  select distinct emp_position_desc bulk collect into pos from HR_AI.HR_EMPLOYEES_T_BAK_20261128 where emp_position_desc is not null;
  select exemption_type, max(exemption_type_desc) bulk collect into x_type, x_desc from HR_AI.HR_MED_EXEMPTIONS_T_BAK_20261128
   group by exemption_type order by 1;
  select exemption_source, max(exemption_source_desc) bulk collect into x_src, x_srcd from HR_AI.HR_MED_EXEMPTIONS_T_BAK_20261128
   group by exemption_source order by 1;

  delete from HR_AI.HR_MED_EXEMPTIONS_T;
  delete from HR_AI.HR_EMPLOYEES_T;

  for n in 1 .. 300000 loop
    r := blank;
    -- the first person of each unit holds its commander's position
    cmd := n <= u_id.count;
    ui := case when cmd then n else pick_unit end;
    r.PRS_ID := 600000 + n;
    r.MIL_NUMBER := to_char(4000000 + mod(cast(n as number) * 7919, 1000000));
    if dbms_random.value < 0.30 then r.NEW_MIL_NO := 'N' || to_char(20000000 + n); end if;
    -- name: first, father, grandfather, family
    r.GENDER := case when not cmd and dbms_random.value < 0.05 then 2 else 1 end;
    r.GENDER_DESC := case r.GENDER when 2 then N'أنثى' else N'ذكر' end;
    fa := rnd(fam_ar.count);
    if r.GENDER = 2 then fe := rnd(f_ar.count); r.FIRST_NAME := f_ar(fe);
    else fe := rnd(m_ar.count); r.FIRST_NAME := m_ar(fe); end if;
    r.FULL_NAME := r.FIRST_NAME || N' ' || m_ar(rnd(m_ar.count)) || N' ' || m_ar(rnd(m_ar.count)) || N' ' || fam_ar(fa);
    r.FULL_NAME_E := initcap(case when r.GENDER = 2 then f_en(fe) else m_en(fe) end) || ' Al ' || initcap(fam_en(fa));
    if cmd or dbms_random.value < 0.90 then
      r.PERSON_USER_ID := case when r.GENDER = 2 then f_en(fe) else m_en(fe) end || '.' || fam_en(fa) || to_char(n);
    end if;
    -- grade: a commander's by the level of the unit, otherwise by the shares above
    if cmd then
      gi := case when u_level(ui) <= 3 then 8 when u_level(ui) <= 5 then 7 when u_level(ui) = 6 then 6 when u_level(ui) = 7 then 5 else 4 end;
    else
      v := dbms_random.value(0, 100); gi := 1;
      while v >= g_cum(gi) loop gi := gi + 1; end loop;
    end if;
    r.GRD_ID := g_id(gi); r.GRADE_NAME := g_nm(gi);
    r.FULL_GRADE_NAME := case when g_id(gi) between 104 and 107 and (cmd or dbms_random.value < 0.5) then g_nm(gi) || N' ركن' else g_nm(gi) end;
    r.MAIN_GRADE_TYPE := case when g_id(gi) >= 300 then 2 else 1 end;
    r.EMPLOYEE_CLASS_DESC := case when g_id(gi) >= 300 then N'مدني' else N'عسكري' end;
    r.NATIONALITY_DESC := N'الإمارات';
    -- job and position
    v := rnd(j_id.count); r.JOB_ID := j_id(v); r.JOB_NAME := j_name(v);
    if cmd then r.POSITION_ID := u_dir(ui); r.EMP_POSITION_DESC := N'قائد الوحدة';
    else r.POSITION_ID := 9100000 + n; r.EMP_POSITION_DESC := pos(rnd(pos.count)); end if;
    -- unit
    r.ORG_UNIT_ID := u_id(ui); r.ORG_UNIT_NAME := u_name(ui); r.ORG_UNIT_FULL_PATH := u_path(ui);
    if u_parent(ui) is not null then r.MAIN_ORG_UNT_ID := u_parent(ui); r.MAIN_ORG_UNIT_NAME := u_name(u_at(u_parent(ui))); end if;
    -- service status
    v := dbms_random.value;
    r.EMP_STATUS := case when cmd or v < 0.88 then 1 when v < 0.96 then 2 when v < 0.99 then 3 else 4 end;
    r.EMP_STATUS_DESC := case r.EMP_STATUS when 1 then N'في الخدمة' when 2 then N'متقاعد' when 3 then N'منتهي الخدمة' else N'مفصول من الخدمة' end;
    r.BIRTH_DATE := date '1966-01-01' + trunc(dbms_random.value(0, 13500));
    r.ENLISTMENT_DATE := least(add_months(r.BIRTH_DATE, 12 * 18 + trunc(dbms_random.value(0, 84))), sysdate - 30);
    if r.EMP_STATUS = 1 then
      v := dbms_random.value;
      r.EMP_WORK_STATUS_DESC := case when cmd or v < 0.80 then N'على رأس العمل' when v < 0.87 then N'إجازة سنوية' when v < 0.90 then N'إعارة'
                                     when v < 0.93 then N'دورة تدريبية' when v < 0.96 then N'إجازة مرضية' else N'مهمة خارجية' end;
      if r.EMP_WORK_STATUS_DESC = N'إعارة' then
        r.DELEGATION_START_DATE := trunc(sysdate) - trunc(dbms_random.value(10, 400));
        r.DELEGATION_EXPECTED_END_DATE := r.DELEGATION_START_DATE + trunc(dbms_random.value(90, 730));
        r.EXTERNAL_ORG_NAME := ext(rnd(ext.count));
      end if;
      v := dbms_random.value;
      if not cmd and v < 0.05 then
        -- attached to another unit
        loop ai := rnd(u_id.count); exit when ai <> ui; end loop;
        r.ANNEXATION_UNIT_ID := u_id(ai); r.ANNEXATION_UNIT_NAME := u_name(ai);
        r.ANNEXATION_DATE := trunc(sysdate) - trunc(dbms_random.value(5, 700));
        if u_parent(ai) is not null then r.MAIN_ANNEXATION_UNIT_ID := u_parent(ai); r.MAIN_ANNEXATION_UNIT_NAME := u_name(u_at(u_parent(ai))); end if;
        r.EMP_UNIT_STATUS_DESC := N'ملحق';
      elsif not cmd and v < 0.075 then r.EMP_UNIT_STATUS_DESC := N'منقول';
      else r.EMP_UNIT_STATUS_DESC := N'ضمن الوحدة'; end if;
    else
      r.EMP_WORK_STATUS_DESC := r.EMP_STATUS_DESC;
      r.EMP_UNIT_STATUS_DESC := N'خارج الوحدة';
      r.END_SERVICE_DATE := trunc(sysdate) - trunc(dbms_random.value(30, 3000));
    end if;
    r.MOBILE := phone('05');
    if dbms_random.value < 0.30 then r.MOBILE2 := phone('05'); end if;
    if dbms_random.value < 0.20 then r.HOME_PHONE_1 := '0' || substr('234679', rnd(6), 1) || lpad(trunc(dbms_random.value(0, 10000000)), 7, '0'); end if;
    if r.PERSON_USER_ID is not null then with_user := with_user + 1; end if;
    k := k + 1; rws(k) := r; total := total + 1;
    if k = 10000 then flush; end if;
  end loop;
  flush;

  -- medical exemptions for about 7,000 people in service
  for i in 1 .. 7000 loop
    pid := 600000 + rnd(300000); ti := rnd(x_type.count); si := rnd(x_src.count); di := rnd(diag.count);
    d0 := trunc(sysdate) - trunc(dbms_random.value(0, 120)); nd := rnd(29);
    insert into HR_AI.HR_MED_EXEMPTIONS_T (ID, PRS_ID, DIR_ID, EXEMPTION_TYPE, EXEMPTION_TYPE_DESC, DATE_FROM, DATE_TO, DIAGNOSIS,
                                           NO_OF_DAYS, EXEMPTION_SOURCE, EXEMPTION_SOURCE_DESC)
    select 800000 + i, e.PRS_ID, null, x_type(ti), x_desc(ti), d0, d0 + nd, diag(di), nd, x_src(si), x_srcd(si)
      from HR_AI.HR_EMPLOYEES_T e where e.PRS_ID = pid and e.EMP_STATUS = 1;
  end loop;
  commit;
  dbms_output.put_line('people ' || total || ', with a directory user ' || with_user);
end;
/

select 'people=' || count(*) || ' active=' || sum(case when emp_status = 1 then 1 else 0 end) || ' users=' || count(person_user_id)
       || ' newmil=' || count(new_mil_no) || ' annexed=' || count(annexation_unit_id) || ' units=' || count(distinct org_unit_id)
  from HR_AI.HR_EMPLOYEES_T;
select 'commanders=' || count(*) from HR_AI.HR_UNITS_T u join HR_AI.HR_EMPLOYEES_T e on e.POSITION_ID = u.DIRECTOR_POS_ID and e.ORG_UNIT_ID = u.ID;
select 'exemptions=' || count(*) from HR_AI.HR_MED_EXEMPTIONS_T;
select 'view=' || count(*) from HR_AI.HR_PRS_EMPLOYEES_ALL;
exit
