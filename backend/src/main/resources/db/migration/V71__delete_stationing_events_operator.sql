-- V71 (owner decision 16 Dec 2026, ADR-134): the role «مشغّل أحداث التمركز» (STATIONING_EVENTS_OPERATOR) and its only permission,
-- «إعادة إرسال أحداث التمركز» (REPLAY_STATIONING_EVENTS), are deleted from the system. The role had no screen, nobody needed it,
-- and no external system receives the events it would have sent again. V63 had left it in place; this reverses that line.
--
-- As V62 and V63 did for the roles before it: every live grant of the role is ended and recorded, the permission name leaves
-- every other role («مدير النظام», «مطور النظام», and any role that was given it in the policy studio), the rows that refer to
-- the role are removed, the role is deleted, and every stored policy version is pruned so that restoring one brings neither back.
--
-- Not touched: the stationing events themselves (stationing_outbox) and their recording with each change.
-- On a database that never had the role, only the permission name is removed from the roles that carry it.

create temporary table adr134_obsolete_roles(code text primary key) on commit drop;
insert into adr134_obsolete_roles(code) values ('STATIONING_EVENTS_OPERATOR');

set local session_replication_role = replica;

create temporary table adr134_ended (kind text, id uuid, role_code text, person_id uuid, organization_id uuid) on commit drop;

insert into adr134_ended
select 'DELEGATION', g.id, m.role_code, g.delegate_id, m.organization_id
  from delegation g join membership m on m.id = g.membership_id
 where m.role_code in (select code from adr134_obsolete_roles) and g.revoked_at is null and g.valid_to > now();
insert into adr134_ended
select 'MEMBERSHIP', id, role_code, person_id, organization_id from membership
 where role_code in (select code from adr134_obsolete_roles) and (valid_to is null or valid_to > now());
insert into adr134_ended
select 'UNIT_GRANT', id, role_code, null, organization_id from unit_grant
 where role_code in (select code from adr134_obsolete_roles) and (valid_to is null or valid_to > now());
insert into adr134_ended
select 'DUTY_PERMIT', id, role_code, person_id, organization_id from duty_permit
 where role_code in (select code from adr134_obsolete_roles) and ended_at is null;
insert into adr134_ended
select 'POSITION_SEAT', id, role_code, null, organization_id from position_seat
 where role_code in (select code from adr134_obsolete_roles) and active;

-- the permission leaves every role, and the role's code leaves the lists of what others may grant
update role_def
   set permissions = array_remove(permissions, 'REPLAY_STATIONING_EVENTS'), updated_at = now()
 where 'REPLAY_STATIONING_EVENTS' = any(permissions);
update role_def
   set grantable_roles = array_remove(grantable_roles, 'STATIONING_EVENTS_OPERATOR')
 where 'STATIONING_EVENTS_OPERATOR' = any(grantable_roles);

delete from delegation
 where membership_id in (select id from membership where role_code in (select code from adr134_obsolete_roles));
delete from membership_scope_target
 where membership_id in (select id from membership where role_code in (select code from adr134_obsolete_roles));
delete from membership where role_code in (select code from adr134_obsolete_roles);
delete from unit_grant where role_code in (select code from adr134_obsolete_roles);
delete from duty_permit where role_code in (select code from adr134_obsolete_roles);
delete from position_seat where role_code in (select code from adr134_obsolete_roles);
delete from access_request_offer where role_code in (select code from adr134_obsolete_roles);
delete from provider_unit where role_code in (select code from adr134_obsolete_roles);
delete from role_def where code in (select code from adr134_obsolete_roles);

-- every stored policy version, so that restoring an old one brings neither the role nor the permission back
update access_policy_version v
   set roles = (
     select coalesce(jsonb_agg(filtered order by n), '[]'::jsonb)
       from jsonb_array_elements(v.roles) with ordinality as t(role, n)
      cross join lateral (select case
        when role->>'code' in (select code from adr134_obsolete_roles) then null
        else jsonb_set(
               jsonb_set(role, '{permissions}', coalesce((
                 select jsonb_agg(p order by i)
                   from jsonb_array_elements_text(case when jsonb_typeof(role->'permissions') = 'array' then role->'permissions' else '[]'::jsonb end) with ordinality as pt(p, i)
                  where p <> 'REPLAY_STATIONING_EVENTS'), '[]'::jsonb)),
               '{grantableRoles}', coalesce((
                 select jsonb_agg(g order by i)
                   from jsonb_array_elements_text(case when jsonb_typeof(role->'grantableRoles') = 'array' then role->'grantableRoles' else '[]'::jsonb end) with ordinality as gt(g, i)
                  where g not in (select code from adr134_obsolete_roles)), '[]'::jsonb))
      end as filtered) f
      where filtered is not null)
 where jsonb_typeof(v.roles) = 'array'
   and (v.roles::text like '%STATIONING_EVENTS_OPERATOR%' or v.roles::text like '%REPLAY_STATIONING_EVENTS%');

insert into audit_event(action, entity_type, entity_id, entity_label, detail, reason)
select 'ACCESS_ROLES_DELETED_PERMANENTLY', 'POLICY', 'V71', 'حذف دور «مشغّل أحداث التمركز» وصلاحيته',
       jsonb_build_object(
         'migration', 'V71', 'decision', 'ADR-134',
         'deletedRoleCodes', (select jsonb_agg(code order by code) from adr134_obsolete_roles),
         'retiredPermissionNames', jsonb_build_array('REPLAY_STATIONING_EVENTS'),
         'ended', coalesce((select jsonb_agg(jsonb_build_object('kind', kind, 'id', id, 'role', role_code, 'person', person_id,
                                                                'organization', organization_id) order by kind, role_code, id)
                              from adr134_ended), '[]')),
       'حذف «مشغّل أحداث التمركز» وصلاحية «إعادة إرسال أحداث التمركز» من النظام — قرار المالك 16 ديسمبر 2026 (ADR-134)';

-- every holder's decisions are reconsidered on the next request
insert into authz_change(person_id, source) values (null, 'V71:grants');
