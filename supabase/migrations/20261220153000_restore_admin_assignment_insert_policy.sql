-- Preserve admin assignment creation while keeping updates RPC-only.
drop policy if exists "Admins create creator assignments" on public.creator_content_assignments;
create policy "Admins create creator assignments"
    on public.creator_content_assignments
    for insert to authenticated
    with check (
        created_by = (select auth.uid())
        and exists (
            select 1
              from public.profiles admin_profile
             where admin_profile.id = (select auth.uid())
               and admin_profile.role = 'admin'
               and admin_profile.account_status = 'active'
        )
    );

comment on policy "Admins create creator assignments" on public.creator_content_assignments is
    'Only active administrators can create paid assignments, attributed to the authenticated admin; status review remains RPC-only.';
