-- TMRKZ :8088 reset (owner, 28 Nov 2026): keep the units, the configuration and the audit log; delete every other record.
-- One transaction. The append-only / no-delete guards of the tables emptied here are lifted inside it and restored before
-- the commit. The platform account admin keeps its person row, sign-in link and its two grants.
\set ON_ERROR_STOP on
begin;

-- the guards of the tables emptied here (BEFORE DELETE)
alter table site disable trigger site_no_delete;
alter table site_geometry_version disable trigger site_geometry_append_only;
alter table decision disable trigger decision_append_only;
alter table approval_document disable trigger approval_document_append_only;
alter table request_revision disable trigger request_revision_append_only;
alter table membership_scope_target disable trigger membership_scope_target_no_update;
alter table signature_evidence disable trigger signature_evidence_append_only;
alter table reservation_change disable trigger reservation_change_append_only;
alter table decision_communication disable trigger decision_communication_append_only;
alter table validation_report disable trigger validation_report_append_only;
alter table resource disable trigger resource_no_delete;

create temp table keep_person on commit drop as select id from person where employee_no = 'PLATFORM-admin';
create temp table keep_membership on commit drop as select m.id from membership m where m.person_id in (select id from keep_person);

-- every table emptied completely: all tables except the configuration, the units, the audit log and the system's own
create temp table wipe(t text primary key) on commit drop;
insert into wipe
select table_name from information_schema.tables
 where table_schema = 'public' and table_type = 'BASE TABLE'
   and table_name not in (
     -- units and their configuration
     'organization', 'organization_level', 'hr_unit', 'org_unit_symbol', 'fyi_main_command', 'fyi_designation',
     'org_responsibility_rule', 'placement_rule', 'provider_unit', 'position_seat',
     -- HR source, mapping and sync history
     'hr_source', 'hr_mapping_version', 'hr_snapshot', 'hr_snapshot_scope', 'hr_sync_run', 'oracle_unit_import_run',
     -- policy, roles, workflows, forms, settings
     'role_def', 'access_policy_version', 'policy_version', 'stationing_policy_version', 'workflow_definition',
     'workflow_version', 'form_definition', 'form_version', 'request_type', 'sign_in_board', 'integration_setting', 'access_request_offer',
     'local_metadata', 'system_setting', 'bootstrap_admin',
     -- audit and permission synchronisation
     'audit_event', 'authz_sync_state', 'authz_tuple', 'authz_change',
     -- map, terrain, PostGIS
     'map_package', 'terrain_dataset', 'terrain_slope', 'spatial_ref_sys', 'layer',
     -- schema history and the workflow engine's definitions
     'flyway_schema_history', 'act_re_deployment', 'act_re_procdef', 'act_re_model', 'act_ge_property', 'act_ge_bytearray',
     'act_id_property',
     -- handled row by row below
     'person', 'identity_link', 'membership', 'membership_scope_target', 'person_directory_profile');

-- empties the listed tables in as many passes as the references need (each attempt in its own subtransaction)
do $$
declare r record; pass int := 0;
begin
  loop
    pass := pass + 1;
    for r in select t from wipe loop
      begin
        execute format('delete from %I', r.t);
      exception when foreign_key_violation then null;
      end;
    end loop;
    -- people's records except the admin's
    begin delete from membership_scope_target where membership_id not in (select id from keep_membership); exception when foreign_key_violation then null; end;
    begin delete from membership where id not in (select id from keep_membership); exception when foreign_key_violation then null; end;
    begin delete from identity_link where person_id not in (select id from keep_person); exception when foreign_key_violation then null; end;
    begin delete from person_directory_profile where person_id not in (select id from keep_person); exception when foreign_key_violation then null; end;
    exit when pass >= 8;
  end loop;
end $$;

-- people: each one nothing kept refers to any more (authors of configuration stay as rows, without links or grants)
do $$
declare p record; kept int := 0; gone int := 0;
begin
  for p in select id from person where id not in (select id from keep_person) loop
    begin
      delete from person where id = p.id;
      gone := gone + 1;
    exception when foreign_key_violation then kept := kept + 1;
    end;
  end loop;
  raise notice 'people deleted: %, kept as authors of configuration: %', gone, kept;
end $$;

-- the posture log the deletions above wrote
delete from posture_change;

-- what is left in the emptied tables (must be nothing)
do $$
declare r record; n bigint; bad text := '';
begin
  for r in select t from wipe loop
    execute format('select count(*) from %I', r.t) into n;
    if n > 0 then bad := bad || r.t || '=' || n || ' '; end if;
  end loop;
  if bad <> '' then raise exception 'not emptied: %', bad; end if;
end $$;

-- run the deferred checks now, so the guards can be restored inside the same transaction
set constraints all immediate;

alter table site enable trigger site_no_delete;
alter table site_geometry_version enable trigger site_geometry_append_only;
alter table decision enable trigger decision_append_only;
alter table approval_document enable trigger approval_document_append_only;
alter table request_revision enable trigger request_revision_append_only;
alter table membership_scope_target enable trigger membership_scope_target_no_update;
alter table signature_evidence enable trigger signature_evidence_append_only;
alter table reservation_change enable trigger reservation_change_append_only;
alter table decision_communication enable trigger decision_communication_append_only;
alter table validation_report enable trigger validation_report_append_only;
alter table resource enable trigger resource_no_delete;

select 'units=' || (select count(*) from organization) || ' people=' || (select count(*) from person)
    || ' links=' || (select count(*) from identity_link) || ' grants=' || (select count(*) from membership)
    || ' sites=' || (select count(*) from site) || ' requests=' || (select count(*) from request) || '+' || (select count(*) from restationing_request)
    || ' audit=' || (select count(*) from audit_event);
commit;
