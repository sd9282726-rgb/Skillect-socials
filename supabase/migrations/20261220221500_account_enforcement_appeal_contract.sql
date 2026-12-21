-- Bootstrap moderation enforcement and appeal fields used by the current workflow.

create table if not exists public.account_enforcements (
  user_id uuid primary key references auth.users(id) on delete cascade,
  status text not null check (status in ('suspended', 'permanent')),
  reason text not null,
  issued_by uuid not null references auth.users(id),
  issued_at timestamptz not null default now(),
  appeal_allowed boolean not null default true,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

alter table public.account_enforcements enable row level security;
revoke all on public.account_enforcements from public, anon;
grant select, insert, update, delete on public.account_enforcements to authenticated;

drop policy if exists "Users and moderators view enforcement status" on public.account_enforcements;
create policy "Users and moderators view enforcement status"
  on public.account_enforcements
  for select to authenticated
  using (user_id = (select auth.uid()) or private.is_moderator());

drop policy if exists "Moderators insert enforcement" on public.account_enforcements;
create policy "Moderators insert enforcement"
  on public.account_enforcements
  for insert to authenticated
  with check (private.is_moderator());

drop policy if exists "Moderators update enforcement" on public.account_enforcements;
create policy "Moderators update enforcement"
  on public.account_enforcements
  for update to authenticated
  using (private.is_moderator())
  with check (private.is_moderator());

drop policy if exists "Moderators delete enforcement" on public.account_enforcements;
create policy "Moderators delete enforcement"
  on public.account_enforcements
  for delete to authenticated
  using (private.is_moderator());

alter table public.moderation_appeals
  add column if not exists enforcement_user_id uuid,
  add column if not exists explanation text,
  add column if not exists moderator_note text,
  add column if not exists reviewed_by uuid references auth.users(id),
  add column if not exists reviewed_at timestamptz;

update public.moderation_appeals
set enforcement_user_id = user_id
where enforcement_user_id is null;

do $appeal_backfill$
begin
  if exists (
    select 1 from information_schema.columns
    where table_schema = 'public'
      and table_name = 'moderation_appeals'
      and column_name = 'reason'
  ) then
    execute $sql$
      update public.moderation_appeals
      set explanation = case
        when length(btrim(coalesce(reason, ''))) >= 20 then left(reason, 5000)
        else left('Legacy appeal details: ' || coalesce(reason, ''), 5000)
      end
      where explanation is null
    $sql$;
  end if;

  if exists (
    select 1 from information_schema.columns
    where table_schema = 'public'
      and table_name = 'moderation_appeals'
      and column_name = 'reviewer_note'
  ) then
    execute $sql$
      update public.moderation_appeals
      set moderator_note = coalesce(nullif(reviewer_note, ''), '')
      where moderator_note is null
    $sql$;
  end if;
end
$appeal_backfill$;

alter table public.moderation_appeals
  alter column enforcement_user_id set not null,
  alter column explanation set not null;

do $appeal_constraints$
begin
  if not exists (
    select 1 from pg_constraint
    where conrelid = 'public.moderation_appeals'::regclass
      and conname = 'moderation_appeals_enforcement_user_id_fkey'
  ) then
    alter table public.moderation_appeals
      add constraint moderation_appeals_enforcement_user_id_fkey
      foreign key (enforcement_user_id)
      references public.account_enforcements(user_id)
      on delete cascade;
  end if;
end
$appeal_constraints$;

alter table public.moderation_appeals
  drop constraint if exists moderation_appeals_status_check;
update public.moderation_appeals
set status = 'accepted'
where status = 'approved';
alter table public.moderation_appeals
  add constraint moderation_appeals_status_check
  check (status in ('pending', 'under_review', 'accepted', 'rejected'));

alter table public.moderation_appeals
  drop constraint if exists moderation_appeals_explanation_check;
alter table public.moderation_appeals
  add constraint moderation_appeals_explanation_check
  check (length(btrim(explanation)) between 20 and 5000);
