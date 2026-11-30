-- «البدء من جديد» (owner, 30 Nov 2026; ADR-126): the system administrator deletes chosen units with their branches (and the
-- people and requests that go with them), every request, or one request from its page. The units table and the append-only
-- request history refuse a delete everywhere else; only a transaction that has declared a purge
-- (set_config('tmrkz.purge', 'on', true), StartFreshService) may delete their rows. An update stays refused, and the audit
-- trail (audit_event), the policies, workflows, forms and HR mappings keep their guards unchanged: the deletion itself is
-- written to the audit trail as one line.

create function mover_forbid_delete_unless_purge() returns trigger language plpgsql as $$
begin
  if coalesce(current_setting('tmrkz.purge', true), '') = 'on' then
    return old;
  end if;
  raise exception '% rows cannot be deleted; retire them instead', tg_table_name using errcode = '42501';
end $$;

create function mover_forbid_change_unless_purge() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' and coalesce(current_setting('tmrkz.purge', true), '') = 'on' then
    return old;
  end if;
  raise exception '% rows are append-only (attempted %)', tg_table_name, tg_op using errcode = '42501';
end $$;

create function membership_scope_target_frozen_unless_purge() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' and coalesce(current_setting('tmrkz.purge', true), '') = 'on' then
    return old;
  end if;
  raise exception 'scope targets are fixed once granted; end the grant and create a new one' using errcode = 'P0001';
end $$;

drop trigger organization_no_delete on organization;
create trigger organization_no_delete before delete on organization
  for each row execute function mover_forbid_delete_unless_purge();

drop trigger decision_append_only on decision;
create trigger decision_append_only before delete or update on decision
  for each row execute function mover_forbid_change_unless_purge();

drop trigger approval_document_append_only on approval_document;
create trigger approval_document_append_only before delete or update on approval_document
  for each row execute function mover_forbid_change_unless_purge();

drop trigger request_revision_append_only on request_revision;
create trigger request_revision_append_only before delete or update on request_revision
  for each row execute function mover_forbid_change_unless_purge();

drop trigger signature_evidence_append_only on signature_evidence;
create trigger signature_evidence_append_only before delete or update on signature_evidence
  for each row execute function mover_forbid_change_unless_purge();

drop trigger validation_report_append_only on validation_report;
create trigger validation_report_append_only before delete or update on validation_report
  for each row execute function mover_forbid_change_unless_purge();

drop trigger decision_communication_append_only on decision_communication;
create trigger decision_communication_append_only before delete or update on decision_communication
  for each row execute function mover_forbid_change_unless_purge();

drop trigger reservation_change_append_only on reservation_change;
create trigger reservation_change_append_only before delete or update on reservation_change
  for each row execute function mover_forbid_change_unless_purge();

drop trigger membership_scope_target_no_update on membership_scope_target;
create trigger membership_scope_target_no_update before delete or update on membership_scope_target
  for each row execute function membership_scope_target_frozen_unless_purge();
