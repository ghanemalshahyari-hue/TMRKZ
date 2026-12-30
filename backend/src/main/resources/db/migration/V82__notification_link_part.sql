-- V82 (ADR-147): a notice may open a part of a page: «#siteSetup/files/<id>», «#settings/identity».
do $$
declare c text;
begin
  for c in select conname from pg_constraint where conrelid = 'notification'::regclass and contype = 'c' and pg_get_constraintdef(oid) like '%link%' loop
    execute format('alter table notification drop constraint %I', c);
  end loop;
end $$;
alter table notification add constraint notification_link_check check (link ~ '^#[A-Za-z]{1,40}(/[a-z]{1,20})?(/[0-9a-f-]{36})?$');
