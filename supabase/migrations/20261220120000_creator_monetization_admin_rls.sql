-- Admin-only operational access for creator monetisation.
-- Moderators are intentionally excluded from financial operations.
do $$
begin
    if to_regclass('public.creator_content_assignments') is null
       or to_regclass('public.creator_payout_requests') is null
       or to_regclass('public.creator_monetization_verifications') is null then
        raise exception 'Creator monetization foundation migration must run first';
    end if;
end;
$$;

grant select, insert, update on table public.creator_content_assignments to authenticated;
grant select, update on table public.creator_payout_requests to authenticated;
grant select, insert, update on table public.creator_monetization_verifications to authenticated;

drop policy if exists "Creators read own or admins read assignments" on public.creator_content_assignments;
create policy "Creators read own or admins read assignments"
    on public.creator_content_assignments for select to authenticated
    using (
        creator_id = (select auth.uid())
        or exists (
            select 1 from public.profiles p
             where p.id = (select auth.uid())
               and p.role = 'admin'
               and p.account_status = 'active'
        )
    );

drop policy if exists "Admins manage creator assignments" on public.creator_content_assignments;
create policy "Admins manage creator assignments"
    on public.creator_content_assignments for all to authenticated
    using (
        exists (
            select 1 from public.profiles p
             where p.id = (select auth.uid())
               and p.role = 'admin'
               and p.account_status = 'active'
        )
    )
    with check (
        exists (
            select 1 from public.profiles p
             where p.id = (select auth.uid())
               and p.role = 'admin'
               and p.account_status = 'active'
        )
    );

drop policy if exists "Creators read own or admins read payout requests" on public.creator_payout_requests;
create policy "Creators read own or admins read payout requests"
    on public.creator_payout_requests for select to authenticated
    using (
        creator_id = (select auth.uid())
        or exists (
            select 1 from public.profiles p
             where p.id = (select auth.uid())
               and p.role = 'admin'
               and p.account_status = 'active'
        )
    );

drop policy if exists "Admins update payout requests" on public.creator_payout_requests;
create policy "Admins update payout requests"
    on public.creator_payout_requests for update to authenticated
    using (
        exists (
            select 1 from public.profiles p
             where p.id = (select auth.uid())
               and p.role = 'admin'
               and p.account_status = 'active'
        )
    )
    with check (
        exists (
            select 1 from public.profiles p
             where p.id = (select auth.uid())
               and p.role = 'admin'
               and p.account_status = 'active'
        )
    );

drop policy if exists "Admins manage monetization verifications" on public.creator_monetization_verifications;
create policy "Admins manage monetization verifications"
    on public.creator_monetization_verifications for all to authenticated
    using (
        exists (
            select 1 from public.profiles p
             where p.id = (select auth.uid())
               and p.role = 'admin'
               and p.account_status = 'active'
        )
    )
    with check (
        exists (
            select 1 from public.profiles p
             where p.id = (select auth.uid())
               and p.role = 'admin'
               and p.account_status = 'active'
        )
    );

comment on policy "Admins manage creator assignments" on public.creator_content_assignments is
    'Only active administrators can create or update paid creator assignments.';
comment on policy "Admins update payout requests" on public.creator_payout_requests is
    'Only active administrators can change payout status or attach payment confirmation.';
comment on policy "Admins manage monetization verifications" on public.creator_monetization_verifications is
    'Only active administrators can record 18+ monetization eligibility decisions.';
