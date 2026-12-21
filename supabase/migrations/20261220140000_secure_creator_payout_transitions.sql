-- Secure admin-only payout transitions.
-- Admins must use this RPC so processed_by is always the authenticated admin.
-- Direct authenticated UPDATE access is removed; no payment is initiated by this function.
revoke update on table public.creator_payout_requests from authenticated;

drop policy if exists "Admins update payout requests" on public.creator_payout_requests;

create or replace function public.admin_transition_creator_payout(
    p_request_id uuid,
    p_next_status text,
    p_payment_reference text default null,
    p_admin_note text default null
)
returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_request public.creator_payout_requests%rowtype;
begin
    if auth.uid() is null or not exists (
        select 1
          from public.profiles admin_profile
         where admin_profile.id = auth.uid()
           and coalesce(auth.jwt() -> 'app_metadata' ->> 'role', '') = 'admin'
           and not exists (
               select 1 from public.account_enforcements enforcement
                where enforcement.user_id = (select auth.uid())
           )
    ) then
        raise exception 'Only active administrators can process creator payouts';
    end if;

    if p_request_id is null
       or p_next_status not in ('approved', 'processing', 'paid', 'failed', 'cancelled')
       or (p_payment_reference is not null and length(btrim(p_payment_reference)) > 200)
       or (p_admin_note is not null and length(btrim(p_admin_note)) > 1000) then
        raise exception 'Invalid payout transition details';
    end if;

    select *
      into v_request
      from public.creator_payout_requests
     where id = p_request_id
     for update;

    if not found then
        raise exception 'Payout request not found';
    end if;

    if not (
        (v_request.status = 'requested' and p_next_status in ('approved', 'failed', 'cancelled'))
        or (v_request.status = 'approved' and p_next_status in ('processing', 'failed', 'cancelled'))
        or (v_request.status = 'processing' and p_next_status in ('paid', 'failed'))
    ) then
        raise exception 'This payout status transition is not allowed';
    end if;

    if p_next_status = 'paid' then
        if p_payment_reference is null or length(btrim(p_payment_reference)) = 0 then
            raise exception 'A successful manual transfer reference is required before marking a payout paid';
        end if;

        update public.creator_payout_requests
           set status = p_next_status,
               payment_reference = btrim(p_payment_reference),
               admin_note = nullif(btrim(coalesce(p_admin_note, '')), ''),
               processed_at = now(),
               processed_by = auth.uid()
         where id = p_request_id;
    else
        if p_payment_reference is not null then
            raise exception 'A payment reference may only be recorded after a successful transfer';
        end if;

        update public.creator_payout_requests
           set status = p_next_status,
               admin_note = nullif(btrim(coalesce(p_admin_note, '')), ''),
               processed_at = now(),
               processed_by = auth.uid()
         where id = p_request_id;
    end if;
end;
$$;

revoke all on function public.admin_transition_creator_payout(uuid, text, text, text) from public, anon;
-- Deliberately keep the legacy manual-transfer transition RPC unavailable to every
-- client role. Direct-bank automated execution is not implemented yet; no client
-- or admin should be able to mark a payout paid through a manual reference.
revoke all on function public.admin_transition_creator_payout(uuid, text, text, text) from public, anon, authenticated;

comment on function public.admin_transition_creator_payout(uuid, text, text, text) is
    'Disabled legacy manual payout transition. No client role may invoke this function; payout execution remains disabled until approved direct-bank UPI automation exists.';
