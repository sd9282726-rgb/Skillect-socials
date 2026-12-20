-- Restrict paid assignment review to a narrow admin RPC.
-- Admins can approve/reject submitted work but cannot rewrite agreed fees or creator identity.
revoke update on table public.creator_content_assignments from authenticated;
drop policy if exists "Admins manage creator assignments" on public.creator_content_assignments;

create or replace function public.admin_review_creator_assignment(
    p_assignment_id uuid,
    p_decision text,
    p_review_note text default null
)
returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_assignment public.creator_content_assignments%rowtype;
begin
    if auth.uid() is null or not exists (
        select 1
          from public.profiles admin_profile
         where admin_profile.id = auth.uid()
           and admin_profile.role = 'admin'
           and admin_profile.account_status = 'active'
    ) then
        raise exception 'Only active administrators can review creator assignments';
    end if;

    if p_assignment_id is null
       or p_decision not in ('approved', 'rejected')
       or (p_review_note is not null and length(btrim(p_review_note)) > 1000) then
        raise exception 'Invalid assignment review details';
    end if;

    select *
      into v_assignment
      from public.creator_content_assignments
     where id = p_assignment_id
     for update;

    if not found then
        raise exception 'Creator assignment not found';
    end if;

    if v_assignment.status <> 'submitted' then
        raise exception 'Only submitted creator assignments can be reviewed';
    end if;

    update public.creator_content_assignments
       set status = p_decision,
           review_note = nullif(btrim(coalesce(p_review_note, '')), ''),
           updated_at = now()
     where id = p_assignment_id;
end;
$$;

revoke all on function public.admin_review_creator_assignment(uuid, text, text) from public, anon;
grant execute on function public.admin_review_creator_assignment(uuid, text, text) to authenticated;

comment on function public.admin_review_creator_assignment(uuid, text, text) is
    'Admin-only review of submitted paid creator work. Approval credits the immutable ledger via trigger; the agreed fee and creator cannot be changed through this RPC.';
