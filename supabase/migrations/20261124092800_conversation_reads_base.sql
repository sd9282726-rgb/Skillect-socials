-- Bootstrap conversation read markers for clean local migration replay.
-- The live project had this table from an older manually applied migration.

create schema if not exists private;
grant usage on schema private to authenticated;

create or replace function private.is_conversation_participant(_conversation_id uuid)
returns boolean
language sql
stable
security definer
set search_path to ''
as $function$
  select exists (
    select 1
    from public.conversation_participants cp
    where cp.conversation_id = _conversation_id
      and cp.user_id = auth.uid()
  );
$function$;

revoke all on function private.is_conversation_participant(uuid) from public, anon;
grant execute on function private.is_conversation_participant(uuid) to authenticated;

create table if not exists public.conversation_reads (
  conversation_id uuid not null references public.conversations(id) on delete cascade,
  user_id uuid not null references auth.users(id) on delete cascade,
  last_read_at timestamptz not null default now(),
  primary key (conversation_id, user_id)
);

create index if not exists conversation_reads_user_id_idx
  on public.conversation_reads (user_id);

alter table public.conversation_reads enable row level security;
revoke all on public.conversation_reads from public, anon;
grant select, insert, update on public.conversation_reads to authenticated;

drop policy if exists "Conversation participants view read markers"
  on public.conversation_reads;
create policy "Conversation participants view read markers"
  on public.conversation_reads
  for select
  to authenticated
  using (private.is_conversation_participant(conversation_id));
