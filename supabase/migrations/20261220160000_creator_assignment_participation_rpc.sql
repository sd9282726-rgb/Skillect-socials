-- Creator-side lifecycle for paid content assignments.
-- Creators can accept an offer and submit a completed deliverable, but cannot
-- edit the creator identity, agreed fee, currency, brief, or assignment terms.
-- The adult-verification trigger remains the final eligibility guard.

create or replace function public.creator_accept_content_assignment(
    p_assignment_id uuid
)
returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_assignment public.creator_content_assignments%rowtype;
begin
    if auth.uid() is null or p_assignment_id is null then
        raise exception 'Sign in and choose a valid creator assignment';
    end if;

    select *
      into v_assignment
      from public.creator_content_assignments
     where id = p_assignment_id
     for update;

    if not found or v_assignment.creator_id is distinct from auth.uid() then
        raise exception 'Creator assignment not found';
    end if;

    if v_assignment.status <> 'offered' then
        raise exception 'Only offered assignments can be accepted';
    end if;

    update public.creator_content_assignments
       set status = 'accepted',
           updated_at = now()
     where id = p_assignment_id;
end;
$$;

create or replace function public.creator_submit_content_assignment(
    p_assignment_id uuid,
    p_submission_url text
)
returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_assignment public.creator_content_assignments%rowtype;
    v_submission_url text;
begin
    if auth.uid() is null or p_assignment_id is null then
        raise exception 'Sign in and choose a valid creator assignment';
    end if;

    v_submission_url := btrim(coalesce(p_submission_url, ''));

    if length(v_submission_url) < 12
       or length(v_submission_url) > 2048
       or v_submission_url !~* '^https://[^[:space:]]+$' then
        raise exception 'Submit a valid HTTPS link to your completed work';
    end if;

    select *
      into v_assignment
      from public.creator_content_assignments
     where id = p_assignment_id
     for update;

    if not found or v_assignment.creator_id is distinct from auth.uid() then
        raise exception 'Creator assignment not found';
    end if;

    if v_assignment.status <> 'accepted' then
        raise exception 'Only accepted assignments can be submitted';
    end if;

    update public.creator_content_assignments
       set status = 'submitted',
           submission_url = v_submission_url,
           updated_at = now()
     where id = p_assignment_id;
end;
$$;

revoke all on function public.creator_accept_content_assignment(uuid) from public, anon;
revoke all on function public.creator_submit_content_assignment(uuid, text) from public, anon;

grant execute on function public.creator_accept_content_assignment(uuid) to authenticated;
grant execute on function public.creator_submit_content_assignment(uuid, text) to authenticated;

comment on function public.creator_accept_content_assignment(uuid) is
    'Allows only the assigned creator to accept an offered paid assignment. Adult eligibility is enforced by the assignment write trigger.';
comment on function public.creator_submit_content_assignment(uuid, text) is
    'Allows only the assigned creator to submit an HTTPS deliverable link for an accepted assignment. Approval and ledger credit remain admin-controlled.';
