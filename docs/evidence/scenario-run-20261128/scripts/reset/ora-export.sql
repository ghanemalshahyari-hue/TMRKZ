set markup csv on delimiter | quote off
set feedback off termout off pagesize 0 heading on trimspool on arraysize 500
alter session set container=FREEPDB1;
spool /tmp/people-export.psv
select PRS_ID, PERSON_USER_ID, nvl(NEW_MIL_NO, MIL_NUMBER) EMPNO, MIL_NUMBER, FIRST_NAME, FULL_NAME, FULL_NAME_E, ORG_UNIT_ID,
       ORG_UNIT_NAME, MAIN_ORG_UNT_ID, FULL_GRADE_NAME, EMP_POSITION_DESC, MOBILE, EMP_STATUS, EMP_STATUS_DESC
  from HR_AI.HR_PRS_EMPLOYEES_ALL order by PRS_ID;
spool off
exit
